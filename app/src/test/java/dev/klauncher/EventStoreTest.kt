package dev.klauncher

import android.Manifest
import android.app.Application
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EventStoreTest {
    private val now = ZonedDateTime.parse("2026-12-28T14:32:00+03:00[Europe/Moscow]")
    private lateinit var app: Application
    private lateinit var provider: CalendarStub

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        provider = CalendarStub(now).apply {
            attachInfo(app, ProviderInfo().apply {
                authority = CalendarContract.AUTHORITY
                exported = true
            })
        }
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
    }

    @After fun tearDown() = provider.shutdown()

    private suspend fun dentist() = app.readAgenda(now, setOf(2)).meetings.single()
    private suspend fun details() = requireNotNull(app.eventDetails(dentist()))

    private suspend fun edit(
        original: EventDetails, title: String = "Новый заголовок",
        start: Long = original.meeting.start, end: Long = original.meeting.end,
    ) = app.updateEvent(original, title, original.location, original.description, start, end)

    @Test fun readAloneOpensPersonalDavEventButSavingNeedsBothPermissions() = runBlocking {
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_CALENDAR)
        assertFalse(app.calendarWriteGranted())
        val event = details()
        assertEquals(CalendarSource(2, "Работа", "work", "at.bitfire.davdroid"), event.source)
        assertEquals(178L, event.meeting.id)
        assertEquals(15 * 60_000L, event.meeting.end - event.meeting.start)
        assertEquals("Стоматолог", event.title)
        assertEquals("Кабинет 12", event.location)
        assertEquals("Взять снимок", event.description)
        // The fixture has HAS_ATTENDEE_DATA=1 and ORIGINAL_ALL_DAY=0, but no invitees or series.
        assertNull(event.readOnlyReason)
        assertEquals(SaveResult.DENIED, edit(event))
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_CALENDAR)
        shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR)
        assertNull(app.eventDetails(event.meeting))
        assertEquals(SaveResult.DENIED, edit(event))
        assertNull(provider.lastUpdate)
    }

    @Test fun standaloneDetailsRefreshTimesAndPreserveRawTextWithoutPlaceholder() = runBlocking {
        val old = dentist()
        provider.changeEvent(178, Events.TITLE to null, Events.EVENT_LOCATION to null,
            Events.DESCRIPTION to "  строка\nещё  ", Events.DTSTART to old.start + 1000, Events.DTEND to old.end + 1000)
        val fresh = requireNotNull(app.eventDetails(old))
        assertEquals("", fresh.title)
        assertEquals("", fresh.location)
        assertEquals("  строка\nещё  ", fresh.description)
        assertEquals(old.copy(title = "Без названия", start = old.start + 1000, end = old.end + 1000), fresh.meeting)
    }

    @Test fun missingWrongCalendarHiddenCancelledOrDeletedEventsDoNotOpen() = runBlocking {
        val event = dentist()
        assertNull(app.eventDetails(event.copy(id = 9999)))
        assertNull(app.eventDetails(event.copy(calendarId = 1)))
        provider.changeSource(2, Calendars.VISIBLE to 0)
        assertNull(app.eventDetails(event))
        provider.changeSource(2, Calendars.VISIBLE to 1)
        provider.changeEvent(178, Events.STATUS to Events.STATUS_CANCELED)
        assertNull(app.eventDetails(event))
        provider.changeEvent(178, Events.STATUS to null, Events.DELETED to 1)
        assertNull(app.eventDetails(event))
    }

    @Test fun recurrenceAndExceptionsKeepTheSelectedOccurrenceAndCannotBeEdited() = runBlocking {
        val instance = dentist()
        provider.changeEvent(178, Events.DTSTART to instance.start - 7 * UTC_DAY_MS, Events.DTEND to null)
        val protections = listOf(
            Events.RRULE to "FREQ=WEEKLY", Events.RDATE to "20261228T143000Z", Events.EXRULE to "FREQ=DAILY",
            Events.EXDATE to "20261225T143000Z", Events.ORIGINAL_ID to 42L, Events.ORIGINAL_SYNC_ID to "parent",
            Events.ORIGINAL_INSTANCE_TIME to instance.start, Events.ORIGINAL_ALL_DAY to 1, Events.DURATION to "PT15M",
        )
        for ((column, value) in protections) {
            provider.changeEvent(178, column to value)
            val event = requireNotNull(app.eventDetails(instance)) { column }
            assertEquals(column, instance, event.meeting)
            assertNotNull(column, event.readOnlyReason)
            assertEquals(column, SaveResult.DENIED, edit(event))
            provider.changeEvent(178, column to null)
        }
        assertNull(provider.lastUpdate)
    }

    @Test fun accessBelowEditorAndInvitationsRemainViewOnly() = runBlocking {
        provider.changeSource(2, Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_CONTRIBUTOR)
        assertNotNull(details().readOnlyReason)
        assertEquals(SaveResult.DENIED, edit(details()))
        provider.changeSource(2, Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_EDITOR)
        provider.changeEvent(178, Events.ORGANIZER to "other", Events.IS_ORGANIZER to 0)
        assertNotNull(details().readOnlyReason)
        provider.changeEvent(178, Events.ORGANIZER to null, Events.SELF_ATTENDEE_STATUS to Attendees.ATTENDEE_STATUS_INVITED)
        assertNotNull(details().readOnlyReason)
        provider.changeEvent(178, Events.SELF_ATTENDEE_STATUS to 0, Events.HAS_ATTENDEE_DATA to 0)
        provider.attendee(28)
        val personal = details()
        assertNull(personal.readOnlyReason)
        provider.attendee(178)
        assertNotNull(details().readOnlyReason)
        assertEquals(SaveResult.CONFLICT, edit(personal))
        assertNull(provider.lastUpdate)
    }

    @Test fun attendeeQueryFailureAllowsViewingButNeverWriting() = runBlocking {
        val original = details()
        provider.attendeeFailure = IllegalArgumentException("Attendee provider unavailable")
        val viewOnly = details()
        assertEquals(original.title, viewOnly.title)
        assertNotNull(viewOnly.readOnlyReason)
        assertEquals(SaveResult.DENIED, edit(viewOnly))
        assertEquals(SaveResult.CONFLICT, edit(original))
        assertNull(provider.lastUpdate)
    }

    @Test fun editsOnlyChangedFieldsOfOneRowAndLeavesTimezoneAndSyncDataAlone() = runBlocking {
        provider.changeEvent(178, Events.EVENT_TIMEZONE to "Europe/Berlin", Events.EVENT_END_TIMEZONE to "Asia/Tokyo")
        val original = details()
        assertEquals(SaveResult.SAVED, edit(original, original.title))
        assertNull(provider.lastUpdate)
        val start = original.meeting.start + 60_000
        val end = original.meeting.end + 60_000
        val result = app.updateEvent(original, original.title, "Кабинет 14", "", start, end)
        assertEquals(SaveResult.SAVED, result)
        assertEquals(setOf(Events.EVENT_LOCATION, Events.DESCRIPTION, Events.DTSTART, Events.DTEND),
            provider.lastUpdate?.keySet())
        val updated = details()
        assertEquals(original.meeting.copy(start = start, end = end), updated.meeting)
        assertEquals("Кабинет 14", updated.location)
        assertEquals("", updated.description)
        val fields = arrayOf(Events.EVENT_TIMEZONE, Events.EVENT_END_TIMEZONE, Events._SYNC_ID, Events.HAS_ALARM)
        provider.query(Events.CONTENT_URI, fields, "${Events._ID} = ?", arrayOf("178"), null).use { c ->
            check(c.moveToFirst())
            assertEquals(listOf("Europe/Berlin", "Asia/Tokyo", "remote-178", "1"), fields.indices.map(c::getString))
        }
        assertEquals("Дизайн-ревью", app.readAgenda(now).meetings.first().title)
    }

    @Test fun rechecksRemoteChangesSeriesCalendarAndEditorAccessBeforeWriting() = runBlocking {
        val original = details()
        provider.changeEvent(178, Events.DESCRIPTION to "С сервера")
        assertEquals(SaveResult.CONFLICT, edit(original))
        provider.changeEvent(178, Events.DESCRIPTION to original.description, Events.RRULE to "FREQ=WEEKLY")
        assertEquals(SaveResult.CONFLICT, edit(original))
        provider.changeEvent(178, Events.RRULE to null, Events.CALENDAR_ID to 1)
        assertEquals(SaveResult.CONFLICT, edit(original))
        provider.changeEvent(178, Events.CALENDAR_ID to 2)
        provider.changeSource(2, Calendars.ACCOUNT_NAME to "other")
        assertEquals(SaveResult.CONFLICT, edit(original))
        provider.changeSource(2, Calendars.ACCOUNT_NAME to "work", Calendars.CALENDAR_ACCESS_LEVEL to Calendars.CAL_ACCESS_READ)
        assertEquals(SaveResult.CONFLICT, edit(original))
        assertNull(provider.lastUpdate)
    }

    @Test fun aChangeDuringUpdateIsNotOverwritten() = runBlocking {
        val original = details()
        provider.beforeUpdate = { provider.changeEvent(178, Events.TITLE to "Обновлено сервером") }
        assertEquals(SaveResult.CONFLICT, edit(original))
        assertEquals("Обновлено сервером", details().title)
    }

    @Test fun rejectsInvalidIntervalsAndKeepsAllDayBoundariesAtUtcMidnight() = runBlocking {
        val event = details()
        assertEquals(SaveResult.FAILED, edit(event, end = event.meeting.start))
        assertEquals(SaveResult.FAILED, edit(event, end = event.meeting.start - 1))
        val utc = now.toLocalDate().atStartOfDay(ZoneOffset.UTC)
        provider.event(2, utc, "Каникулы", utc.plusDays(1), allDay = true)
        val meeting = app.readSchedule(now.toLocalDate(), now.zone, setOf(2)).meetings.first()
        val allDay = requireNotNull(app.eventDetails(meeting))
        assertEquals(SaveResult.FAILED, edit(allDay, start = meeting.start + 1))
        assertEquals(SaveResult.FAILED, edit(allDay, end = meeting.end - 1))
        assertNull(provider.lastUpdate)
        assertEquals(SaveResult.SAVED, edit(allDay, allDay.title, end = meeting.end + UTC_DAY_MS))
        assertEquals(setOf(Events.DTEND), provider.lastUpdate?.keySet())
        val tomorrow = app.readSchedule(now.toLocalDate().plusDays(1), now.zone, setOf(2))
        assertEquals(meeting.copy(end = meeting.end + UTC_DAY_MS), tomorrow.meetings.first())
    }

    @Test fun providerDenialAndOutageDoNotReportSuccess() = runBlocking {
        val event = details()
        provider.beforeUpdate = { throw SecurityException() }
        assertEquals(SaveResult.DENIED, edit(event))
        provider.beforeUpdate = { throw IllegalStateException() }
        assertEquals(SaveResult.FAILED, edit(event))
        assertNull(provider.lastUpdate)
    }
}
