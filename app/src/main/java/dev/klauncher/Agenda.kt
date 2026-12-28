package dev.klauncher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val ru = Locale.forLanguageTag("ru-RU")
internal val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", ru)
internal const val UTC_DAY_MS = 86_400_000L

internal data class CalendarSource(val id: Long, val name: String, val account: String, val type: String)
internal data class Meeting(
    val id: Long, val start: Long, val title: String, val allDay: Boolean, val end: Long, val calendarId: Long,
)
internal data class Agenda(val allowed: Boolean = false, val meetings: List<Meeting> = emptyList())

internal fun String?.calendarLabel(): String = this?.takeIf { it.isNotBlank() } ?: "Без названия"

internal fun Context.calendarGranted(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

internal suspend fun Context.calendarSources(): List<CalendarSource> = withContext(Dispatchers.IO) {
    if (!calendarGranted()) return@withContext emptyList()
    val columns = arrayOf(
        Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE,
    )
    try {
        contentResolver.query(
            Calendars.CONTENT_URI, columns, "${Calendars.VISIBLE} = ?", arrayOf("1"),
            "${Calendars.CALENDAR_DISPLAY_NAME} ASC, ${Calendars._ID} ASC",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val name = c.getString(1).calendarLabel()
                    add(CalendarSource(c.getLong(0), name, c.getString(2).orEmpty(), c.getString(3).orEmpty()))
                }
            }
        }.orEmpty()
    } catch (_: RuntimeException) {
        // Permission may have been revoked or the provider may be unavailable.
        emptyList()
    }
}

/** Null follows all visible calendars, including ones added later; an empty set opts out. */
internal suspend fun Context.readAgenda(
    now: ZonedDateTime, selected: Set<Long>? = null,
): Agenda = readMeetings(now.toLocalDate(), now.zone, selected, now.toInstant().toEpochMilli())

internal suspend fun Context.readSchedule(
    date: LocalDate, zone: ZoneId, selected: Set<Long>? = null,
): Agenda = readMeetings(date, zone, selected, null)

private suspend fun Context.readMeetings(
    date: LocalDate, zone: ZoneId, selected: Set<Long>?, now: Long?,
): Agenda = withContext(Dispatchers.IO) {
    if (!calendarGranted()) return@withContext Agenda()
    if (selected?.isEmpty() == true) return@withContext Agenda(true)
    val midnight = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val start = now ?: date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val uri = Instances.CONTENT_URI.buildUpon().apply {
        // All-day events use UTC dates, even when the calendar is in another time zone.
        ContentUris.appendId(this, minOf(midnight, start))
        ContentUris.appendId(this, maxOf(end, midnight + UTC_DAY_MS))
    }.build()
    val meetings = mutableListOf<Meeting>()
    try {
        val columns = arrayOf(
            Instances.EVENT_ID, Instances.BEGIN, Instances.END, Events.TITLE, Events.ALL_DAY, Events.CALENDAR_ID,
        )
        val where = buildString {
            append("${Calendars.VISIBLE} = ? AND (${Events.STATUS} IS NULL OR ${Events.STATUS} != ?)")
            if (selected != null) append(" AND ${Events.CALENDAR_ID} IN (${selected.joinToString { "?" }})")
        }
        val args = arrayOf("1", Events.STATUS_CANCELED.toString()) + selected.orEmpty().map { it.toString() }
        // The dashboard prioritizes the next timed events; the full day starts with all-day events.
        val allDayOrder = if (now == null) "DESC" else "ASC"
        val order = "${Events.ALL_DAY} $allDayOrder, ${Instances.BEGIN} ASC"
        contentResolver.query(uri, columns, where, args, order)?.use { c ->
            while (c.moveToNext()) {
                val allDay = c.getInt(4) != 0
                val from = c.getLong(1)
                val to = c.getLong(2)
                val overlaps = if (allDay) from <= midnight && to > midnight else from < end && to > start
                if (overlaps) meetings += Meeting(
                    c.getLong(0), from, c.getString(3).calendarLabel(), allDay, to, c.getLong(5),
                )
                if (now != null && meetings.size == 3) break
            }
        }
        Agenda(true, meetings)
    } catch (_: SecurityException) {
        Agenda()
    } catch (_: RuntimeException) {
        // Some devices have no calendar provider. The date strip still works.
        Agenda(true)
    }
}
