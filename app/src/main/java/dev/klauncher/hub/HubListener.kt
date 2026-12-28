package dev.klauncher.hub

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.annotation.MainThread
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Confined to the main thread, like listener callbacks since Android N.
private var listener: WeakReference<HubListener>? = null
private val published = MutableStateFlow(HubState())

private fun detach(source: HubListener) {
    if (listener?.get() !== source) return
    listener = null
    published.value = HubState()
}

class HubListener : NotificationListenerService() {
    private var sync: Job? = null
    private val revision = MutableStateFlow(0L)
    private val history by lazy { HubHistory(this) }

    override fun onListenerConnected() {
        sync?.cancel()
        listener = WeakReference(this)
        published.value = HubState()
        sync = CoroutineScope(Dispatchers.Main.immediate).launch {
            // Conflate bursts of updates and read a complete snapshot off the UI thread.
            revision.collect {
                val snapshot = withContext(Dispatchers.IO) {
                    val state = systemCall { readSnapshot() } ?: HubState()
                    // The activity can be stopped. History failures must not disconnect live actions.
                    ensureActive()
                    if (state.connected) systemCall { history.record(state.items) }
                    state
                }
                if (listener?.get() === this@HubListener) published.value = snapshot
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) { revision.value++ }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { revision.value++ }
    override fun onNotificationRankingUpdate(rankingMap: RankingMap) { revision.value++ }

    override fun onListenerDisconnected() {
        sync?.cancel()
        sync = null
        detach(this)
    }

    override fun onDestroy() {
        onListenerDisconnected()
        super.onDestroy()
    }

    private fun readSnapshot(): HubState {
        if (!HubStore.accessGranted(this)) return HubState()
        val active = activeNotifications ?: return HubState()
        val ranks = currentRanking
        val labels = mutableMapOf<String, String>()
        return hubSnapshot(active.mapNotNull { sbn ->
            // A malformed third-party parcel should not hide the rest of the inbox.
            systemCall {
                val rank = Ranking().takeIf { ranks?.getRanking(sbn.key, it) == true }
                if (rank?.hidden() == true) return@systemCall null
                val app = labels.getOrPut(sbn.packageName) {
                    systemCall {
                        packageManager.getApplicationInfo(sbn.packageName, 0)
                            .loadLabel(packageManager).toString()
                    } ?: sbn.packageName
                }
                sbn.toNotice(app, rank)
            }
        })
    }

    private fun Ranking.hidden(): Boolean {
        // Low importance and silent delivery do not mean hidden from the notification list.
        if (importance == NotificationManager.IMPORTANCE_NONE) return true
        return Build.VERSION.SDK_INT >= 28 && (isSuspended ||
            suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST != 0)
    }

    private fun StatusBarNotification.toNotice(app: String, rank: Ranking?): Notice {
        val n = notification
        val extras = n.extras ?: Bundle.EMPTY
        val media = n.category == Notification.CATEGORY_TRANSPORT ||
            extras.containsKey(Notification.EXTRA_MEDIA_SESSION)
        val person = n.category == Notification.CATEGORY_MESSAGE || n.category == Notification.CATEGORY_CALL ||
            extras.containsKey(Notification.EXTRA_MESSAGES) ||
            (Build.VERSION.SDK_INT >= 31 && (rank?.isConversation == true ||
                n.category == Notification.CATEGORY_MISSED_CALL))
        val title = extras.preview(Notification.EXTRA_TITLE, Notification.EXTRA_TITLE_BIG)
        val body = if (media) {
            extras.preview(Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT)
        } else {
            extras.preview(Notification.EXTRA_BIG_TEXT, Notification.EXTRA_TEXT).ifEmpty {
                extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()
                    ?.toString()?.trim()?.take(512).orEmpty()
            }
        }
        val item = HubItem(
            key = key, packageName = packageName, app = app, title = title.ifEmpty { app },
            body = body, time = postTime, canReply = n.replyTarget() != null,
            canDismiss = isClearable, isPerson = person,
            profile = user.hashCode(),
            conversationId = n.shortcutId?.takeIf(String::isNotBlank)
                ?: if (Build.VERSION.SDK_INT >= 30) rank?.channel?.conversationId else null,
            conversationTitle = extras.preview(Notification.EXTRA_CONVERSATION_TITLE),
            // Notification.group is set by the sender, not the automatic system grouping.
            group = n.group?.takeIf(String::isNotBlank),
        )
        return Notice(
            item = item, groupKey = groupKey, summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            permanent = !isClearable || isOngoing || n.category == Notification.CATEGORY_SERVICE ||
                n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
            media = media,
        )
    }
}

private fun Bundle.preview(vararg keys: String): String = keys.firstNotNullOfOrNull {
    getCharSequence(it)?.toString()?.trim()?.takeIf(String::isNotEmpty)?.take(512)
}.orEmpty()

// Do not cache intents: they can be canceled or replaced under the same notification key.
private fun Notification.replyTarget(): Pair<PendingIntent, RemoteInput>? {
    val legacy = actions.orEmpty().mapNotNull { action ->
        val target = action.actionIntent ?: return@mapNotNull null
        if (Build.VERSION.SDK_INT >= 31 && (target.isImmutable || action.isAuthenticationRequired)) {
            return@mapNotNull null
        }
        val input = action.remoteInputs?.singleOrNull { it.allowFreeFormInput } ?: return@mapNotNull null
        if (Build.VERSION.SDK_INT >= 28) {
            when (action.semanticAction) {
                Notification.Action.SEMANTIC_ACTION_REPLY -> return target to input
                Notification.Action.SEMANTIC_ACTION_NONE -> Unit
                else -> return@mapNotNull null
            }
        }
        target to input
    }
    // Without a semantic reply action, do not guess between multiple input forms.
    return legacy.singleOrNull()
}

object HubStore {
    val state: StateFlow<HubState> = published.asStateFlow()

    fun accessGranted(context: Context): Boolean = systemCall {
        val component = ComponentName(context, HubListener::class.java)
        if (Build.VERSION.SDK_INT >= 27) {
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(component) == true
        } else {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?.split(':')?.any { ComponentName.unflattenFromString(it) == component } == true
        }
    } == true

    @MainThread
    fun open(context: Context, key: String): Boolean = act(key) { sbn ->
        val intent = sbn.notification.contentIntent ?: return@act false
        if (Build.VERSION.SDK_INT >= 34 && intent.isActivity) {
            // Grant launch privileges only for the activity explicitly opened by the user.
            val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
            )
            intent.send(context, 0, null, null, null, null, options.toBundle())
        } else {
            intent.send(context, 0, null)
        }
        true
    }

    @MainThread
    fun reply(context: Context, recipient: HubItem, text: String): Boolean = act(recipient.key) { sbn ->
        if (text.isBlank() || recipient !in state.value.items || sbn.postTime != recipient.time ||
            sbn.packageName != recipient.packageName || sbn.user.hashCode() != recipient.profile) return@act false
        val (intent, input) = sbn.notification.replyTarget() ?: return@act false
        val results = Bundle().apply { putCharSequence(input.resultKey, text) }
        val fillIn = Intent()
        RemoteInput.addResultsToIntent(arrayOf(input), fillIn, results)
        intent.send(context, 0, fillIn)
        true
    }

    @MainThread
    fun dismiss(key: String): Boolean = act(key) { sbn ->
        if (!sbn.isClearable) return@act false
        cancelNotification(key)
        true
    }

    @MainThread
    fun snooze(key: String): Boolean = act(key) { sbn ->
        if (!sbn.isClearable) return@act false
        snoozeNotification(key, 3_600_000L)
        true
    }

    // True means Android accepted the dispatch, not that a remote app completed it.
    private fun act(key: String, action: HubListener.(StatusBarNotification) -> Boolean): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val source = listener?.get() ?: return false
        val item = state.value.items.firstOrNull { it.key == key } ?: return false
        if (!accessGranted(source)) {
            detach(source)
            return false
        }
        return systemCall {
            val live = source.getActiveNotifications(arrayOf(key))?.singleOrNull {
                it.key == item.key && it.postTime == item.time
            } ?: return@systemCall false
            source.action(live)
        } == true
    }
}

// Android calls can fail on revocation, dead intents, unavailable packages or bad parcels.
private inline fun <T> systemCall(block: () -> T): T? = try {
    block()
} catch (_: Exception) {
    null
}
