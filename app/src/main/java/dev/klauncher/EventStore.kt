package dev.klauncher

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.core.content.ContextCompat
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class EventDetails(
    val meeting: Meeting,
    val source: CalendarSource,
    val title: String,
    val location: String,
    val description: String,
    val readOnlyReason: String?,
    internal val row: Map<String, String?> = emptyMap(),
    internal val access: Int = 0,
    internal val owner: String = "",
)

internal enum class SaveResult { SAVED, CONFLICT, DENIED, FAILED }

internal fun Context.calendarWriteGranted(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

private val seriesColumns = arrayOf(
    Events.RRULE, Events.RDATE, Events.EXRULE, Events.EXDATE, Events.ORIGINAL_ID, Events.ORIGINAL_SYNC_ID,
    Events.ORIGINAL_INSTANCE_TIME,
)

// Keep the raw values, including SQL nulls, as a precondition for the eventual update.
private val eventColumns = arrayOf(
    Events._ID, Events.CALENDAR_ID, Events.DELETED, Events.STATUS, Events.TITLE, Events.EVENT_LOCATION,
    Events.DESCRIPTION, Events.ALL_DAY, Events.DTSTART, Events.DTEND, Events.DURATION, Events.EVENT_TIMEZONE,
    Events.EVENT_END_TIMEZONE, Events.ORGANIZER, Events.IS_ORGANIZER, Events.SELF_ATTENDEE_STATUS,
    Events.ORIGINAL_ALL_DAY, *seriesColumns,
)

internal data class EventCalendar(val source: CalendarSource, val access: Int, val owner: String) {
    // Contributors can add events. Editing an existing row still requires CAL_ACCESS_EDITOR.
    val canCreate get() = access >= Calendars.CAL_ACCESS_CONTRIBUTOR
}

private val calendarColumns = arrayOf(
    Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.ACCOUNT_TYPE,
    Calendars.CALENDAR_ACCESS_LEVEL, Calendars.OWNER_ACCOUNT,
)

private fun Cursor.eventCalendar() = EventCalendar(
    CalendarSource(getLong(0), getString(1).calendarLabel(), getString(2).orEmpty(), getString(3).orEmpty()),
    getInt(4), getString(5).orEmpty(),
)

private fun Context.visibleSource(id: Long): EventCalendar? = contentResolver.query(
    Calendars.CONTENT_URI, calendarColumns, "${Calendars._ID} = ? AND ${Calendars.VISIBLE} = 1", arrayOf("$id"), null,
)?.use { c ->
    if (c.moveToFirst()) c.eventCalendar().takeIf { it.access >= Calendars.CAL_ACCESS_READ } else null
}

internal suspend fun Context.writableCalendars(selected: Set<Long>?): List<EventCalendar> = withContext(Dispatchers.IO) {
    if (!calendarGranted() || selected?.isEmpty() == true) return@withContext emptyList()
    try {
        contentResolver.query(
            Calendars.CONTENT_URI, calendarColumns, "${Calendars.VISIBLE} = 1", null,
            "${Calendars.CALENDAR_DISPLAY_NAME} ASC, ${Calendars._ID} ASC",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val calendar = c.eventCalendar()
                    if (calendar.canCreate && (selected == null || calendar.source.id in selected)) add(calendar)
                }
            }
        }.orEmpty()
    } catch (_: RuntimeException) {
        emptyList()
    }
}

private fun Context.readEvent(meeting: Meeting): EventDetails? {
    val calendar = visibleSource(meeting.calendarId) ?: return null
    val row = contentResolver.query(
        Events.CONTENT_URI, eventColumns, "${Events._ID} = ? AND ${Events.CALENDAR_ID} = ?",
        arrayOf(meeting.id.toString(), meeting.calendarId.toString()), null,
    )?.use { c ->
        if (!c.moveToFirst()) return null
        eventColumns.associateWith { c.getString(c.getColumnIndexOrThrow(it)) }
    } ?: return null
    if (row[Events.DELETED] == "1" || row[Events.STATUS] == Events.STATUS_CANCELED.toString()) return null

    val series = row[Events.ORIGINAL_ALL_DAY] == "1" || seriesColumns.any { !row[it].isNullOrEmpty() }
    val duration = !row[Events.DURATION].isNullOrEmpty()
    val title = row[Events.TITLE].orEmpty()
    // The master row describes the first occurrence, not the one the user opened.
    val times = if (series || duration) meeting else meeting.copy(
        start = row[Events.DTSTART]?.toLongOrNull() ?: return null,
        end = row[Events.DTEND]?.toLongOrNull() ?: return null,
    )
    val organizer = row[Events.ORGANIZER]
    val invited = !organizer.isNullOrBlank() && row[Events.IS_ORGANIZER] != "1" &&
        !organizer.equals(calendar.owner, ignoreCase = true)
    val selfStatus = row[Events.SELF_ATTENDEE_STATUS]?.toIntOrNull() ?: Attendees.ATTENDEE_STATUS_NONE
    val reason = when {
        calendar.access < Calendars.CAL_ACCESS_EDITOR -> "Этот календарь доступен только для чтения."
        series -> "Повторяющиеся встречи пока можно только посмотреть."
        duration -> "Встречи с заданной длительностью пока можно только посмотреть."
        invited || selfStatus != Attendees.ATTENDEE_STATUS_NONE -> WITH_GUESTS
        else -> when (hasAttendees(meeting.id)) {
            true -> WITH_GUESTS
            false -> null
            null -> "Не удалось проверить участников. Можно только посмотреть."
        }
    }
    return EventDetails(
        times.copy(title = title.calendarLabel(), allDay = row[Events.ALL_DAY] == "1"),
        calendar.source, title, row[Events.EVENT_LOCATION].orEmpty(), row[Events.DESCRIPTION].orEmpty(),
        reason, row, calendar.access, calendar.owner,
    )
}

private const val WITH_GUESTS = "Встречи с участниками пока можно только посмотреть."

// HAS_ATTENDEE_DATA may be set for personal DAVx⁵ events too. Check the actual rows.
private fun Context.hasAttendees(id: Long): Boolean? = try {
    contentResolver.query(
        Attendees.CONTENT_URI, arrayOf(Attendees.EVENT_ID), "${Attendees.EVENT_ID} = ?", arrayOf("$id"), null,
    )?.use { it.moveToFirst() }
} catch (_: RuntimeException) {
    null
}

internal suspend fun Context.eventDetails(meeting: Meeting): EventDetails? = withContext(Dispatchers.IO) {
    if (!calendarGranted()) return@withContext null
    try {
        readEvent(meeting)
    } catch (_: RuntimeException) {
        null
    }
}

internal suspend fun Context.insertEvent(
    calendar: EventCalendar, title: String, location: String, description: String, start: Long, end: Long, zone: ZoneId,
): SaveResult = withContext(Dispatchers.IO) {
    if (!calendarGranted() || !calendarWriteGranted() || !calendar.canCreate) return@withContext SaveResult.DENIED
    if (title.isBlank() || end <= start) return@withContext SaveResult.FAILED
    try {
        // A sync may have removed, replaced or downgraded the chosen account during editing.
        if (visibleSource(calendar.source.id) != calendar) return@withContext SaveResult.CONFLICT
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendar.source.id)
            put(Events.TITLE, title)
            put(Events.EVENT_LOCATION, location)
            put(Events.DESCRIPTION, description)
            put(Events.DTSTART, start)
            put(Events.DTEND, end)
            put(Events.EVENT_TIMEZONE, zone.id)
            put(Events.ALL_DAY, 0)
        }
        if (contentResolver.insert(Events.CONTENT_URI, values) == null) SaveResult.FAILED else SaveResult.SAVED
    } catch (_: SecurityException) {
        SaveResult.DENIED
    } catch (_: RuntimeException) {
        SaveResult.FAILED
    }
}

internal suspend fun Context.updateEvent(
    original: EventDetails, title: String, location: String, description: String, start: Long, end: Long,
): SaveResult = withContext(Dispatchers.IO) {
    if (!calendarGranted() || !calendarWriteGranted() || original.readOnlyReason != null) {
        return@withContext SaveResult.DENIED
    }
    if (end <= start) return@withContext SaveResult.FAILED
    if (original.meeting.allDay && (start % UTC_DAY_MS != 0L || end % UTC_DAY_MS != 0L)) {
        return@withContext SaveResult.FAILED
    }
    try {
        val current = readEvent(original.meeting)
        if (current == null || current.readOnlyReason != null || current != original) {
            return@withContext SaveResult.CONFLICT
        }
        val values = ContentValues().apply {
            if (title != current.title) put(Events.TITLE, title)
            if (location != current.location) put(Events.EVENT_LOCATION, location)
            if (description != current.description) put(Events.DESCRIPTION, description)
            if (start != current.meeting.start) put(Events.DTSTART, start)
            if (end != current.meeting.end) put(Events.DTEND, end)
        }
        if (values.size() == 0) return@withContext SaveResult.SAVED

        // A sync may still race the re-read. Match this ID, calendar and exact event snapshot,
        // and write only the requested fields as an ordinary app, never as a sync adapter.
        val where = current.row.entries.joinToString(" AND ") { (column, value) ->
            if (value == null) "$column IS NULL" else "$column=?"
        }
        val args = current.row.values.filterNotNull().toTypedArray()
        when (contentResolver.update(Events.CONTENT_URI, values, where, args)) {
            1 -> SaveResult.SAVED
            0 -> SaveResult.CONFLICT
            else -> SaveResult.FAILED
        }
    } catch (_: SecurityException) {
        SaveResult.DENIED
    } catch (_: RuntimeException) {
        SaveResult.FAILED
    }
}
