package dev.klauncher

import android.Manifest.permission.READ_CALENDAR
import android.Manifest.permission.WRITE_CALENDAR
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class NewEventFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val now = ZonedDateTime.parse("2026-12-28T14:32:00+03:00[Europe/Moscow]")
    private val activity get() = compose.activity
    private val ui get() = activity.launcher
    private val panel get() = ui.planner
    private lateinit var calendar: RecordingCalendar

    @Before fun setUp() = compose.runOnIdle {
        val app = activity.application
        shadowOf(app).grantPermissions(READ_CALENDAR)
        shadowOf(app).denyPermissions(WRITE_CALENDAR)
        calendar = RecordingCalendar(now).apply {
            attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY; exported = true })
        }
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, calendar)
        ui.dayClock = { now }
        ui.refreshDay(now)
    }

    @After fun tearDown() = calendar.shutdown()

    private fun await(condition: () -> Boolean) = compose.waitUntil(5000) { compose.waitForIdle(); condition() }

    private fun key(code: Int, shift: Boolean = false) = compose.runOnIdle {
        val t = SystemClock.uptimeMillis()
        val flags = if (shift) KeyEvent.META_SHIFT_ON else 0
        activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, flags))
        activity.dispatchKeyEvent(KeyEvent(t, t + 40, KeyEvent.ACTION_UP, code, 0, flags))
        Unit
    }

    @Suppress("DEPRECATION")
    private fun respond(permission: String, grant: Boolean) = compose.runOnIdle {
        val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
        assertEquals(listOf(permission), request.requestedPermissions.toList())
        if (grant) shadowOf(activity.application).grantPermissions(permission)
        val result = if (grant) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(result))
    }

    @Test fun nKeepsTheSelectedDayAndOnlyValidSaveCanRequestWriteOrInsert() {
        compose.runOnIdle { ui.calendar(); panel.changeDay(1) }
        key(KeyEvent.KEYCODE_N)
        await { panel.draft != null && !panel.loading }
        assertEquals(EventTimes("29.12.2026 09:00", "29.12.2026 10:00"), panel.draft?.times)
        assertEquals(listOf(1L, 2L), panel.destinations.map { it.source.id })
        assertNull(panel.draft?.destination)
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertTrue(panel.problem.contains("название"))
        compose.onNodeWithContentDescription("Название").assertIsFocused().performTextReplacement("Осмотр")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertTrue(panel.problem.contains("Выбери календарь"))
        compose.onNodeWithText("Выбери календарь").performClick()
        compose.onNodeWithText("Работа · DAVx⁵").performClick()
        compose.onNodeWithContentDescription("Конец").performTextReplacement("29.12.2026 08:00")
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertTrue(panel.problem.contains("позже"))
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertTrue(calendar.inserts.isEmpty())
        compose.onNodeWithContentDescription("Конец").performTextReplacement("29.12.2026 10:00")
        compose.runOnIdle { ui.refreshDay(now.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))) }
        key(KeyEvent.KEYCODE_ENTER, shift = true)
        assertTrue(calendar.inserts.isEmpty())
        // The system permission dialog is the only activity this flow may start.
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(activity).nextStartedActivity?.action)
        respond(WRITE_CALENDAR, grant = true)
        await { panel.draft == null && panel.rows.any { it.title == "Осмотр" } }
        val row = calendar.inserts.single()
        assertEquals(2L, requireNotNull(row.getAsLong(Events.CALENDAR_ID)))
        assertEquals("Europe/Moscow", row.getAsString(Events.EVENT_TIMEZONE))
        assertEquals(Instant.parse("2026-12-29T06:00:00Z").toEpochMilli(), requireNotNull(row.getAsLong(Events.DTSTART)))
        assertEquals(Instant.parse("2026-12-29T07:00:00Z").toEpochMilli(), requireNotNull(row.getAsLong(Events.DTEND)))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun readGrantOnlyOpensEditorAndDeniedWriteOrAccountChangeNeverInserts() {
        compose.runOnIdle {
            calendar.data.changeSource(1, Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_READ)
            shadowOf(activity.application).denyPermissions(READ_CALENDAR)
            ui.newEvent()
            assertNull(panel.draft)
        }
        respond(READ_CALENDAR, grant = true)
        await { panel.draft != null && !panel.loading }
        assertEquals(2L, panel.draft?.destination?.source?.id)
        assertEquals(EventTimes("28.12.2026 15:00", "28.12.2026 16:00"), panel.draft?.times)
        assertTrue(calendar.inserts.isEmpty())
        compose.onNodeWithContentDescription("Название").performTextReplacement("Черновик")
        compose.onNodeWithText("Сохранить").performClick()
        respond(WRITE_CALENDAR, grant = false)
        await { panel.problem.contains("Нет права на запись") }
        assertEquals("Черновик", panel.draft?.title)
        compose.runOnIdle {
            shadowOf(activity.application).grantPermissions(WRITE_CALENDAR)
            calendar.data.changeSource(2, Calendars.OWNER_ACCOUNT to "other")
            panel.save()
        }
        await { panel.problem.contains("Календарь изменился") }
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithText("Не сохранять").performClick()
        await { panel.draft == null && !panel.loading }
        assertTrue(calendar.inserts.isEmpty())
    }

    @Test fun explicitFiltersAndDisabledCalendarsNeverFallBackToAnotherAccount() {
        calendar.data.changeSource(2, Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_CONTRIBUTOR)
        runBlocking {
            assertEquals(listOf(2L), activity.writableCalendars(setOf(2, 3)).map { it.source.id })
            assertTrue(activity.writableCalendars(emptySet()).isEmpty())
            assertTrue(activity.writableCalendars(setOf(3, 99)).isEmpty())
        }
        compose.runOnIdle {
            calendar.data.changeSource(1, Calendars.VISIBLE to 0)
            calendar.data.changeSource(2, Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_READ)
            ui.newEvent()
        }
        await { !panel.loading }
        assertTrue(panel.destinations.isEmpty())
        compose.onNodeWithText("Календари").performClick()
        assertEquals(Page.PREFERENCES, ui.page)
        assertEquals(Section.CALENDARS, ui.prefs.section)
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertTrue(calendar.inserts.isEmpty())
    }
}

/** Reuse the SQLite fixture for real queries. Only this flow admits inserts, never updates. */
private class RecordingCalendar(now: ZonedDateTime) : ContentProvider() {
    val data = CalendarStub(now)
    val inserts = mutableListOf<ContentValues>()
    override fun onCreate() = data.onCreate()
    override fun shutdown() = data.shutdown()
    override fun getType(uri: Uri) = null
    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?,
    ) = data.query(uri, projection, selection, args, sort)

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        check(uri == Events.CONTENT_URI)
        val row = ContentValues(requireNotNull(values))
        val zone = ZoneId.of(requireNotNull(row.getAsString(Events.EVENT_TIMEZONE)))
        fun time(field: String) = Instant.ofEpochMilli(requireNotNull(row.getAsLong(field))).atZone(zone)
        val id = 10_000L + inserts.size
        data.event(requireNotNull(row.getAsLong(Events.CALENDAR_ID)), time(Events.DTSTART),
            requireNotNull(row.getAsString(Events.TITLE)),
            end = time(Events.DTEND), location = row.getAsString(Events.EVENT_LOCATION),
            description = row.getAsString(Events.DESCRIPTION), id = id)
        inserts += row
        return ContentUris.withAppendedId(uri, id)
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = error("update")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("delete")
}
