package dev.klauncher

import android.Manifest
import android.app.Application
import android.content.pm.ProviderInfo
import android.provider.CalendarContract
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
class AgendaTest {
    private val now = ZonedDateTime.parse("2026-12-28T14:32:00+03:00[Europe/Moscow]")
    private lateinit var app: Application
    private lateinit var provider: CalendarStub

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        provider = CalendarStub(now).apply {
            attachInfo(app, ProviderInfo().apply {
                authority = CalendarContract.AUTHORITY
                exported = true
            })
        }
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
    }

    @After fun tearDown() = provider.shutdown()

    @Test fun allVisibleIncludesNewSourcesWhileExplicitSelectionStaysFixed() = runBlocking {
        provider.event(3, now.plusMinutes(1), "Скрыто")
        provider.event(2, now.plusMinutes(2), "Отмена", status = CalendarContract.Events.STATUS_CANCELED)
        assertEquals(
            listOf(
                CalendarSource(1, "Общий", "cloud", "com.google"),
                CalendarSource(2, "Работа", "work", "at.bitfire.davdroid"),
            ),
            app.calendarSources(),
        )
        val initial = app.readAgenda(now)
        assertEquals(listOf("Дизайн-ревью", "Стоматолог", "Ужин с Аней"), initial.meetings.map { it.title })
        val times = listOf(28L, 178L, 268L).map { now.plusMinutes(it).toInstant().toEpochMilli() }
        assertEquals(times, initial.meetings.map { it.start })
        provider.source(4, "Другой", "test", "test.sync")
        provider.event(4, now.plusMinutes(3), "Новая встреча")
        assertEquals(setOf(1L, 2L, 4L), app.calendarSources().map { it.id }.toSet())
        assertEquals("Новая встреча", app.readAgenda(now).meetings.first().title)
        assertEquals(initial, app.readAgenda(now, setOf(1, 2)))
    }

    @Test fun switchingToDavOnlyFiltersBeforeTheLimitAndNoneDoesNotMeanAll() = runBlocking {
        provider.event(2, now.plusMinutes(300), "Поздняя встреча")
        assertEquals(3, app.readAgenda(now).meetings.size)
        val dav = app.calendarSources().single { it.type == "at.bitfire.davdroid" }
        val selected = app.readAgenda(now, setOf(dav.id))
        assertEquals(listOf("Стоматолог", "Поздняя встреча"), selected.meetings.map { it.title })
        assertEquals(Agenda(true), app.readAgenda(now, emptySet()))
        assertEquals(Agenda(true), app.readAgenda(now, setOf(3, 99)))
    }

    @Test fun todayUsesLocalTimeForTimedMeetingsAndUtcDatesForAllDay() = runBlocking {
        val midnight = now.toLocalDate().atStartOfDay(ZoneOffset.UTC)
        val tomorrow = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        provider.source(4, "Тест", "test", "test.sync")
        provider.event(4, now.minusMinutes(15), "Закончилось")
        provider.event(4, now.minusMinutes(5), "Сейчас")
        provider.event(4, tomorrow.minusMinutes(1), "Поздно")
        provider.event(4, tomorrow, "Завтра")
        provider.event(4, midnight.minusDays(1), "Вчера", midnight, allDay = true)
        provider.event(4, midnight, "Весь день", midnight.plusDays(1), allDay = true)
        provider.event(4, midnight.plusDays(1), "Завтра весь день", midnight.plusDays(2), allDay = true)
        val today = app.readAgenda(now, setOf(4)).meetings
        assertEquals(listOf("Сейчас", "Поздно", "Весь день"), today.map { it.title })
        assertEquals(listOf(false, false, true), today.map { it.allDay })
    }

    @Test fun fullDayStartsWithAllDayKeepsPastMeetingsAndDoesNotTruncate() = runBlocking {
        val date = now.toLocalDate()
        val utc = date.atStartOfDay(ZoneOffset.UTC)
        provider.event(2, utc.minusDays(1), "Поездка", utc.plusDays(1), allDay = true)
        provider.event(3, now.plusMinutes(1), "Скрыто")
        provider.event(2, now.plusMinutes(2), "Отмена", status = CalendarContract.Events.STATUS_CANCELED)
        val schedule = app.readSchedule(date, now.zone, null)
        assertEquals(
            listOf("Поездка", "Завершено", "Дизайн-ревью", "Стоматолог", "Ужин с Аней"),
            schedule.meetings.map { it.title },
        )
        val dav = app.readSchedule(date, now.zone, setOf(2)).meetings
        assertEquals(listOf("Поездка", "Стоматолог"), dav.map { it.title })
        assertEquals(2L, dav.last().calendarId)
        assertEquals(now.plusMinutes(193).toInstant().toEpochMilli(), dav.last().end)
        assertEquals(Agenda(true), app.readSchedule(date, now.zone, emptySet()))
    }

    @Test fun scheduleUsesLocalDayBoundariesEvenOnA25HourDayAndUtcForAllDayDates() = runBlocking {
        val date = LocalDate.of(2026, 11, 1)
        val zone = ZoneId.of("America/Los_Angeles")
        val utc = date.atStartOfDay(ZoneOffset.UTC)
        val start = date.atStartOfDay(zone)
        val end = date.plusDays(1).atStartOfDay(zone)
        provider.source(4, "Другой", "test", "test.sync")
        provider.event(4, start.minusMinutes(15), "До полуночи", start)
        provider.event(4, start.minusMinutes(5), "С ночи")
        provider.event(4, end.minusMinutes(1), "Перед полуночью")
        provider.event(4, end, "Завтра")
        provider.event(4, utc.minusDays(1), "Вчера", utc, allDay = true)
        provider.event(4, utc, "Сегодня", utc.plusDays(1), allDay = true)
        provider.event(4, utc.plusDays(1), "Завтра весь день", utc.plusDays(2), allDay = true)
        assertEquals(
            listOf("Сегодня", "С ночи", "Перед полуночью"),
            app.readSchedule(date, zone, setOf(4)).meetings.map { it.title },
        )
    }

    @Test fun deniedOrRevokedPermissionAndMissingProviderFailSafely() = runBlocking {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR)
        assertEquals(emptyList<CalendarSource>(), app.calendarSources())
        assertEquals(Agenda(), app.readAgenda(now))
        assertEquals(Agenda(), app.readAgenda(now, emptySet()))
        assertEquals(Agenda(), app.readSchedule(now.toLocalDate(), now.zone, emptySet()))
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        provider.failure = SecurityException()
        assertEquals(emptyList<CalendarSource>(), app.calendarSources())
        assertEquals(Agenda(), app.readAgenda(now))
        provider.failure = IllegalArgumentException("No calendar provider")
        assertEquals(emptyList<CalendarSource>(), app.calendarSources())
        assertEquals(Agenda(true), app.readAgenda(now))
    }
}
