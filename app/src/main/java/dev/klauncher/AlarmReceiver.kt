package dev.klauncher

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

internal const val FIRE = "dev.klauncher.alarm.FIRE"
internal const val FALLBACK = "dev.klauncher.alarm.FALLBACK"
internal const val SNOOZE = "dev.klauncher.alarm.SNOOZE"
internal const val DONE = "dev.klauncher.alarm.DONE"

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> ToolAlarms(context).restore(reboot = true)
            Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> ToolAlarms(context).restore()
            FIRE, FALLBACK, SNOOZE, DONE -> ToolAlarms(context).receive(intent)
        }
    }
}

internal fun ToolAlarm.broadcast(context: Context, action: String): Intent =
    Intent(context, AlarmReceiver::class.java).setAction(action).setData(token)

internal fun ToolAlarm.intent(context: Context, action: String): PendingIntent =
    checkNotNull(PendingIntent.getBroadcast(context, 0, broadcast(context, action), PendingIntent.FLAG_IMMUTABLE))

internal class AlarmNotifications(private val app: Context) {
    private val manager = app.getSystemService(NotificationManager::class.java)

    fun enabled(): Boolean = runCatching {
        val service = manager ?: return false
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        if (!service.areNotificationsEnabled()) return false
        if (service.getNotificationChannel(CHANNEL) == null) {
            service.createNotificationChannel(
                NotificationChannel(CHANNEL, "Таймеры и напоминания", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val channel = service.getNotificationChannel(CHANNEL) ?: return false
        channel.importance != NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    fun show(alarm: ToolAlarm): Boolean {
        val service = manager ?: return false
        if (!enabled()) return false
        return try {
            val heading = if (alarm.timer) "Таймер истёк" else "Напоминание"
            val redacted = Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_tool_alarm).setContentTitle(heading).build()
            val done = alarm.intent(app, DONE)
            val notification = Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_tool_alarm)
                .setCategory(if (alarm.timer) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
                .setContentTitle(heading).setContentText(alarm.title)
                .setStyle(Notification.BigTextStyle().bigText(alarm.title))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(redacted)
                .setOnlyAlertOnce(true).setAutoCancel(true)
                .setContentIntent(done).setDeleteIntent(done)
                .addAction(Notification.Action.Builder(null, "Отложить на 10 мин", alarm.intent(app, SNOOZE)).build())
                .addAction(Notification.Action.Builder(null, "Готово", done).build())
                .build()
            service.notify(alarm.id, NOTICE_ID, notification)
            true
        } catch (_: RuntimeException) {
            false // includes revocation after enabled()
        }
    }

    fun hide(id: String) {
        runCatching { manager?.cancel(id, NOTICE_ID) }
    }

    fun visibleIds(): Set<String>? = runCatching {
        manager?.activeNotifications?.filter { it.id == NOTICE_ID }?.mapNotNull { it.tag }?.toSet()
    }.getOrNull()

    private companion object {
        const val CHANNEL = "tool_alarms"
        const val NOTICE_ID = 1
    }
}
