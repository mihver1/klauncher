package dev.klauncher

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import androidx.core.net.toUri
import java.util.UUID
import kotlin.math.abs
import org.json.JSONObject

internal data class ToolAlarm(
    val id: String,
    val title: String,
    val atMillis: Long,
    val timer: Boolean,
    internal val elapsedAt: Long = 0,
    internal val boot: Int = -1,
    internal val revision: Int = 0,
    internal val posted: Boolean = false,
) {
    // Timers, relative reminders and snoozes use elapsed time, independently of notification category.
    val relative get() = timer || elapsedAt != 0L || revision > 0
    val token: Uri get() = "klauncher://alarm/$revision/$id".toUri()
}

internal class ToolAlarms(context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("tool_alarms", Context.MODE_PRIVATE)
    private val manager = app.getSystemService(AlarmManager::class.java)
    private val notices = AlarmNotifications(app)
    private val boot by lazy {
        runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    }

    fun canNotify(): Boolean = notices.enabled()

    fun exact(): Boolean = manager != null && (Build.VERSION.SDK_INT < 31 ||
        runCatching { manager.canScheduleExactAlarms() }.getOrDefault(false))

    // A read-only snapshot, including inexact alarms still awaiting delivery.
    fun active(): List<ToolAlarm> = records().filterNot { it.posted }.map { it.rebased() }.sortedBy { it.atMillis }

    // Posted notifications still hold a slot for their snooze action.
    fun hasRoom(count: Int) = synchronized(lock) { records().size + count <= MAX_ITEMS }

    fun schedule(
        title: String, atMillis: Long, timer: Boolean, relative: Boolean = timer, requireExact: Boolean = false,
    ): ToolAlarm? = synchronized(lock) {
        if (!validTitle(title) || !canNotify() || records().size >= MAX_ITEMS) return null
        val wall = now()
        if (atMillis <= wall || atMillis > MAX_DATE) return null
        val text = title.trim().ifEmpty { if (timer) "Таймер" else "Напоминание" }
        val alarm = ToolAlarm(
            UUID.randomUUID().toString(), text, atMillis, timer,
            elapsedAt = if (timer || relative) SystemClock.elapsedRealtime() + (atMillis - wall) else 0, boot = boot,
        )
        alarm.takeIf { install(it, requireExact) }
    }

    fun cancel(id: String): Boolean = synchronized(lock) {
        val alarm = read(id, prefs.all[id]) ?: return false
        forget(id)
        if (alarm.posted) notices.hide(id) else disarm(alarm)
        true
    }

    fun restore(reboot: Boolean = false) = synchronized(lock) {
        val visible by lazy { notices.visibleIds() }
        for (alarm in records()) {
            if (alarm.posted) {
                // Android can remove a notification without sending its delete intent.
                if (visible?.contains(alarm.id) == false) forget(alarm.id)
            } else {
                refresh(alarm, reboot)
            }
        }
    }

    internal fun receive(intent: Intent): Unit = synchronized(lock) {
        val id = intent.data?.lastPathSegment ?: return
        val alarm = read(id, prefs.all[id]) ?: return
        // Do not trust metadata from intents. Every snooze invalidates all previous actions.
        if (intent.data != alarm.token) return
        when (intent.action) {
            FIRE, FALLBACK -> if (!alarm.posted) refresh(alarm, false)
            DONE -> if (alarm.posted) cancel(id)
            SNOOZE -> if (alarm.posted && canNotify()) {
                val next = alarm.copy(
                    atMillis = now() + SNOOZE_MS, elapsedAt = SystemClock.elapsedRealtime() + SNOOZE_MS,
                    boot = boot, revision = alarm.revision + 1, posted = false,
                )
                if (install(next)) notices.hide(id)
            }
        }
    }

    private fun ToolAlarm.rebased(reboot: Boolean = false): ToolAlarm {
        if (!relative) return this
        val elapsed = SystemClock.elapsedRealtime()
        val wall = now()
        if (reboot || this.boot != this@ToolAlarms.boot) {
            // elapsedRealtime restarts at boot. Count the time spent powered off as well.
            return copy(elapsedAt = elapsed + (atMillis - wall), boot = this@ToolAlarms.boot)
        }
        val projected = wall + (elapsedAt - elapsed)
        // Ignore sampling jitter; a wall-clock correction must not alter a countdown.
        return if (abs(projected - atMillis) < 1_000L) this else copy(atMillis = projected)
    }

    private fun refresh(saved: ToolAlarm, reboot: Boolean) {
        val alarm = saved.rebased(reboot)
        val due = if (alarm.relative) alarm.elapsedAt <= SystemClock.elapsedRealtime() else alarm.atMillis <= now()
        if (!due) {
            if (alarm != saved) save(alarm)
            arm(alarm)
            return
        }
        disarm(alarm)
        if (notices.show(alarm)) save(alarm.copy(posted = true)) else forget(alarm.id)
    }

    private fun install(alarm: ToolAlarm, requireExact: Boolean = false): Boolean {
        if (!arm(alarm, requireExact)) {
            disarm(alarm)
            return false
        }
        save(alarm)
        return true
    }

    private fun arm(alarm: ToolAlarm, requireExact: Boolean = false): Boolean {
        val service = manager ?: return false
        val type = if (alarm.relative) AlarmManager.ELAPSED_REALTIME_WAKEUP else AlarmManager.RTC_WAKEUP
        val time = if (alarm.relative) alarm.elapsedAt else alarm.atMillis
        return try {
            val operation = alarm.intent(app, FIRE)
            val precise = exact()
            if (Build.VERSION.SDK_INT >= 31 && precise) {
                // On Android 12+ revocation kills the process and removes exact alarms
                // without a broadcast. Keep one later inexact wakeup until first delivery.
                service.setAndAllowWhileIdle(type, time + 60_000, alarm.intent(app, FALLBACK))
            }
            if (precise) {
                try {
                    service.setExactAndAllowWhileIdle(type, time, operation)
                    return true
                } catch (_: SecurityException) {
                    // Access can change after canScheduleExactAlarms().
                }
            }
            if (requireExact) return false
            service.setAndAllowWhileIdle(type, time, operation)
            if (Build.VERSION.SDK_INT >= 31) cancelOperation(alarm, FALLBACK)
            true
        } catch (_: RuntimeException) {
            false // e.g. a device-specific AlarmManager quota
        }
    }

    private fun disarm(alarm: ToolAlarm) {
        cancelOperation(alarm, FIRE)
        if (Build.VERSION.SDK_INT >= 31) cancelOperation(alarm, FALLBACK)
    }

    private fun cancelOperation(alarm: ToolAlarm, action: String) {
        runCatching {
            val operation = PendingIntent.getBroadcast(
                app, 0, alarm.broadcast(app, action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
            ) ?: return
            manager?.cancel(operation)
            operation.cancel()
        }
    }

    private fun forget(id: String) = prefs.edit { remove(id) }

    private fun save(alarm: ToolAlarm) {
        val json = JSONObject().put("title", alarm.title).put("at", alarm.atMillis).put("timer", alarm.timer)
            .put("elapsed", alarm.elapsedAt).put("boot", alarm.boot).put("revision", alarm.revision)
            .put("posted", alarm.posted)
        prefs.edit { putString(alarm.id, json.toString()) }
    }

    private fun records() = prefs.all.mapNotNull { (id, value) -> read(id, value) }

    private fun read(id: String, value: Any?): ToolAlarm? = runCatching {
        if (value !is String || UUID.fromString(id).toString() != id) return null
        val json = JSONObject(value)
        ToolAlarm(
            id, json.getString("title"), json.getLong("at"), json.getBoolean("timer"),
            json.getLong("elapsed"), json.getInt("boot"), json.getInt("revision"), json.getBoolean("posted"),
        ).takeIf {
            validTitle(it.title) && it.title.isNotBlank() && it.atMillis in 1..MAX_DATE &&
                it.revision >= 0 && (!it.relative || it.posted || it.elapsedAt in 1..MAX_DATE)
        }
    }.getOrNull()

    private fun validTitle(title: String) = title.length <= 512 && title.none { it.isISOControl() }

    companion object {
        // Reserve space for both operations of each item, including a later snooze.
        const val MAX_ITEMS = 100
        private const val MAX_DATE = 253_402_300_799_999L // year 9999
        private const val SNOOZE_MS = 10 * 60_000L
        private val lock = Any() // shared by the receiver and all UI/store instances
    }
}
