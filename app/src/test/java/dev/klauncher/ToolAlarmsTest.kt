package dev.klauncher

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolAlarmsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val service = requireNotNull(app.getSystemService(AlarmManager::class.java))
    private val notifications = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private val scheduled get() = shadowOf(service).scheduledAlarms
    @Suppress("DEPRECATION") // Robolectric 4.15.1 exposes no getter for the pending operation.
    private val ShadowAlarmManager.ScheduledAlarm.pending get() = requireNotNull(operation)
    private val shown get() = shadowOf(notifications).allNotifications
    private val store = ToolAlarms(app)

    @Before fun allowNotifications() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
    }

    private fun PendingIntent.snapshot() = Intent(shadowOf(this).savedIntent)
    private fun deliver(intent: Intent) = AlarmReceiver().onReceive(app, intent)
    private fun timer() = requireNotNull(store.schedule("Чай", System.currentTimeMillis() + 60_000, true))

    @Test fun independentTimersSurviveRestartAndCancelledIntentsCannotFire() {
        val first = timer()
        val cancelled = scheduled.single().pending.snapshot()
        val second = requireNotNull(store.schedule(first.title, first.atMillis, true))
        val reminder = requireNotNull(store.schedule("Звонок", first.atMillis + 60_000, false))
        assertNotEquals(first.id, second.id)
        assertEquals(3, scheduled.map { it.pending }.distinct().size)
        assertTrue(scheduled.all { it.pending.isImmutable && it.isAllowWhileIdle })
        assertEquals(ComponentName(app, AlarmReceiver::class.java), cancelled.component)
        assertNull(cancelled.extras)
        assertEquals(AlarmManager.RTC_WAKEUP, scheduled.single { it.triggerAtMs == reminder.atMillis }.getType())
        assertTrue(ToolAlarms(app).cancel(first.id))
        assertFalse(store.cancel(first.id))
        assertEquals(listOf(second, reminder), store.active())
        service.cancelAll()
        deliver(Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        deliver(Intent(Intent.ACTION_TIMEZONE_CHANGED))
        assertEquals(2, scheduled.size)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        deliver(cancelled)
        assertTrue(shown.isEmpty())
        deliver(scheduled.single { it.getType() == AlarmManager.ELAPSED_REALTIME_WAKEUP }.pending.snapshot())
        assertEquals(listOf(reminder), store.active())
        assertEquals(Notification.CATEGORY_ALARM, shown.single().category)
        deliver(shown.single().contentIntent.snapshot())
        assertTrue(shown.isEmpty())
    }

    @Test fun grantAddsOneSafetyWakeupAndRevokingExactDoesNotLoseOrDuplicateTimer() {
        val timer = timer()
        assertFalse(store.exact())
        assertEquals(ShadowAlarmManager.WINDOW_HEURISTIC, scheduled.single().windowLengthMs)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        repeat(2) { deliver(Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)) }
        assertTrue(store.exact())
        val exact = scheduled.single { it.windowLengthMs == ShadowAlarmManager.WINDOW_EXACT }
        val backup = scheduled.single { it.windowLengthMs == ShadowAlarmManager.WINDOW_HEURISTIC }
        assertEquals(exact.triggerAtMs + 60_000, backup.triggerAtMs)
        val stale = exact.pending.snapshot()
        val fallback = backup.pending.snapshot()
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        service.cancel(exact.pending) // what Android removes on revocation
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        deliver(fallback)
        deliver(stale)
        deliver(fallback)
        assertTrue(scheduled.isEmpty())
        assertTrue(store.active().isEmpty())
        assertEquals(1, shown.size)
        assertTrue(store.cancel(timer.id))
        deliver(stale)
        assertTrue(shown.isEmpty())
    }

    @Test fun reminderIsPrivateAndSnoozeIsTenMinutesWithFreshActions() {
        var wall = 1_800_000_000_000L
        val clock = ToolAlarms(app) { wall }
        val reminder = requireNotNull(clock.schedule("Позвонить врачу", wall + 60_000, false))
        val fire = scheduled.single().pending.snapshot()
        clock.receive(fire) // early signal must not trigger a notification
        clock.receive(Intent(fire).setAction(SNOOZE))
        assertEquals(listOf(reminder), clock.active())
        assertTrue(shown.isEmpty())
        wall = reminder.atMillis
        clock.receive(fire)
        val notice = shown.single()
        assertEquals(Notification.CATEGORY_REMINDER, notice.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility)
        assertEquals(reminder.title, notice.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(notice.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(notice.contentIntent, notice.deleteIntent)
        val (delay, done) = notice.actions.map { it.actionIntent }
        assertTrue(delay.isImmutable && done.isImmutable)
        assertNotEquals(delay, done)
        assertEquals(notice.contentIntent, done)
        val snooze = delay.snapshot()
        val dismiss = done.snapshot()
        assertNull(snooze.extras)
        ToolAlarms(app) { wall }.restore()
        repeat(2) { clock.receive(snooze) }
        clock.receive(dismiss)
        clock.receive(fire)
        assertTrue(shown.isEmpty())
        val pending = clock.active().single()
        assertEquals(reminder.id, pending.id)
        assertFalse(pending.timer)
        assertEquals(wall + 600_000, pending.atMillis)
        val wake = scheduled.single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, wake.getType())
        assertEquals(SystemClock.elapsedRealtime() + 600_000, wake.triggerAtMs)
        wall += 600_000
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        clock.receive(wake.pending.snapshot())
        clock.receive(dismiss)
        clock.receive(snooze)
        val fresh = shown.single().deleteIntent.snapshot()
        assertNotEquals(fresh.data, dismiss.data)
        deliver(fresh)
        deliver(snooze)
        assertTrue(shown.isEmpty())
        assertTrue(scheduled.isEmpty())
        assertFalse(clock.cancel(pending.id))
    }

    @Test fun relativeReminderKeepsElapsedDeadlineAndReminderCategoryWhenClockChanges() {
        var wall = 1_800_000_000_000L
        val clock = ToolAlarms(app) { wall }
        val alarm = requireNotNull(clock.schedule("Перерыв", wall + 60_000, timer = false, relative = true))
        val wake = scheduled.single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, wake.getType())
        wall += 3_600_000
        clock.restore()
        assertTrue(shown.isEmpty())
        assertEquals(wall + 60_000, clock.active().single().atMillis)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        clock.receive(alarm.broadcast(app, FIRE))
        assertEquals(Notification.CATEGORY_REMINDER, shown.single().category)
    }

    @Test fun clockCorrectionPreservesCountdownAndRebootUsesPersistedWallDeadline() {
        var wall = 1_800_000_000_000L
        val clock = ToolAlarms(app) { wall }
        val timer = requireNotNull(clock.schedule("", wall + 120_000, true))
        val reminder = requireNotNull(clock.schedule("Звонок", wall + 600_000, false))
        wall += 180_000
        clock.restore()
        assertEquals(wall + 120_000, clock.active().first().atMillis)
        assertEquals(timer.elapsedAt, scheduled.single { it.getType() == AlarmManager.ELAPSED_REALTIME_WAKEUP }.triggerAtMs)
        assertEquals(reminder, clock.active().last())
        wall += 45_000
        service.cancelAll()
        ToolAlarms(app) { wall }.restore(reboot = true)
        assertEquals(2, scheduled.size)
        val elapsed = scheduled.single { it.getType() == AlarmManager.ELAPSED_REALTIME_WAKEUP }.triggerAtMs
        assertEquals(SystemClock.elapsedRealtime() + 75_000, elapsed)
        assertTrue(shown.isEmpty())
        wall += 80_000
        ToolAlarms(app) { wall }.restore(reboot = true)
        clock.restore()
        assertEquals(1, shown.size)
        assertEquals(listOf(reminder), clock.active())
    }

    @Test fun strictMacroSignalsNeverDowngradeAndPostedNotificationsStillReserveCapacity() {
        val due = System.currentTimeMillis() + 60_000
        assertNull(store.schedule("Тест", due, true, requireExact = true))
        assertTrue(scheduled.isEmpty() && store.active().isEmpty())
        val alarm = timer()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        deliver(alarm.broadcast(app, FIRE))
        assertTrue(store.active().isEmpty())
        assertTrue(store.hasRoom(ToolAlarms.MAX_ITEMS - 1))
        assertFalse(store.hasRoom(ToolAlarms.MAX_ITEMS))
        assertTrue(store.cancel(alarm.id))
        assertTrue(store.hasRoom(ToolAlarms.MAX_ITEMS))
    }

    @Test fun invalidInputAndBlockedNotificationsNeverCreateGhostAlarms() {
        val future = System.currentTimeMillis() + 60_000
        assertNull(store.schedule("Нет", 0, true))
        assertNull(store.schedule("Нет", Long.MAX_VALUE, true))
        assertNull(store.schedule("a".repeat(513), future, true))
        timer()
        val fire = scheduled.single().pending.snapshot()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(store.canNotify())
        assertNull(store.schedule("Нет", future, false))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        deliver(fire)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        store.restore()
        assertTrue(store.active().isEmpty() && shown.isEmpty() && scheduled.isEmpty())
        shadowOf(notifications).setNotificationsEnabled(false)
        assertFalse(store.canNotify())
        shadowOf(notifications).setNotificationsEnabled(true)
        val channel = notifications.notificationChannels.single()
        notifications.createNotificationChannel(
            NotificationChannel(channel.id, channel.name, NotificationManager.IMPORTANCE_NONE),
        )
        assertFalse(store.canNotify())
        assertNull(store.schedule("Нет", System.currentTimeMillis() + 60_000, false))
    }

    @Test fun concurrentExactOperationsAreBoundedAndBothAreRemovedOnCancellation() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val items = List(ToolAlarms.MAX_ITEMS) { timer() }
        assertNull(store.schedule("Лишний", System.currentTimeMillis() + 60_000, true))
        assertEquals(2 * ToolAlarms.MAX_ITEMS, scheduled.size)
        assertTrue(store.cancel(items.first().id))
        assertEquals(2 * (ToolAlarms.MAX_ITEMS - 1), scheduled.size)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        store.restore()
        assertEquals(ToolAlarms.MAX_ITEMS - 1, scheduled.size)
        assertTrue(scheduled.all { it.windowLengthMs == ShadowAlarmManager.WINDOW_HEURISTIC })
    }
}
