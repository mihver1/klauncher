package dev.klauncher

import android.content.ContentUris
import android.content.Context
import android.os.CancellationSignal
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val MAX_INSTANCES = 4096

/** Only the time window and calendar filters leave the launcher, never the search words. */
internal suspend fun Context.searchMeetings(
    terms: List<String>, now: ZonedDateTime, selected: Set<Long>?, limit: Int = 5,
): List<Meeting> = withContext(Dispatchers.IO) {
    if (limit <= 0 || terms.none { it.isNotBlank() } || selected?.isEmpty() == true || !calendarGranted()) {
        return@withContext emptyList()
    }
    suspendCancellableCoroutine { request ->
        val signal = CancellationSignal()
        request.invokeOnCancellation { signal.cancel() }
        val hits = try {
            matchingInstances(terms, now, selected, limit, signal)
        } catch (cancelled: CancellationException) {
            request.cancel(cancelled)
            return@suspendCancellableCoroutine
        } catch (_: RuntimeException) {
            emptyList() // Provider unavailable, permission revoked or profile locked.
        }
        request.resume(if (calendarGranted()) hits else emptyList())
    }
}

private data class RankedMeeting(val meeting: Meeting, val past: Boolean, val rank: Long)

private fun Context.matchingInstances(
    terms: List<String>, now: ZonedDateTime, selected: Set<Long>?, limit: Int, signal: CancellationSignal,
): List<Meeting> {
    val first = now.toLocalDate().minusDays(30)
    val afterLast = now.toLocalDate().plusDays(91)
    val from = first.atStartOfDay(now.zone).toInstant().toEpochMilli()
    val until = afterLast.atStartOfDay(now.zone).toInstant().toEpochMilli()
    val current = now.toInstant().toEpochMilli()
    val uri = Instances.CONTENT_URI.buildUpon().apply {
        // Include both local timed boundaries and the UTC dates stored for all-day events.
        ContentUris.appendId(this, minOf(from, first.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()))
        ContentUris.appendId(this, maxOf(until, afterLast.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()))
    }.build()
    val columns = arrayOf(
        Instances.EVENT_ID, Instances.BEGIN, Instances.END, Events.TITLE, Events.ALL_DAY, Events.CALENDAR_ID,
    )
    val where = buildString {
        append("${Calendars.VISIBLE} = ? AND (${Events.STATUS} IS NULL OR ${Events.STATUS} != ?)")
        if (selected != null) append(" AND ${Events.CALENDAR_ID} IN (${selected.joinToString { "?" }})")
    }
    val args = arrayOf("1", Events.STATUS_CANCELED.toString()) + selected.orEmpty().map { it.toString() }

    // Rank all-day dates alongside local meetings, but retain the provider timestamps for opening.
    fun localMidnight(utc: Long) = Instant.ofEpochMilli(utc).atZone(ZoneOffset.UTC).toLocalDate()
        .atStartOfDay(now.zone).toInstant().toEpochMilli()

    val hits = mutableListOf<RankedMeeting>()
    contentResolver.query(uri, columns, where, args, "${Instances.BEGIN} ASC", signal)?.use { c ->
        var remaining = MAX_INSTANCES
        while (remaining-- > 0 && c.moveToNext()) {
            signal.throwIfCanceled()
            val title = c.getString(3)
            if (title.isNullOrBlank() || !matchesUniversal(title, terms)) continue
            val meeting = Meeting(c.getLong(0), c.getLong(1), title, c.getInt(4) != 0, c.getLong(2), c.getLong(5))
            val start = if (meeting.allDay) localMidnight(meeting.start) else meeting.start
            val end = if (meeting.allDay) localMidnight(meeting.end) else meeting.end
            if (start >= until || end <= from) continue
            val past = end <= current
            hits += RankedMeeting(meeting, past, if (past) -end else maxOf(current, start))
        }
    }
    signal.throwIfCanceled()
    // Pick the closest occurrence of each series before applying the result limit.
    return hits.sortedWith(compareBy({ it.past }, { it.rank }, { it.meeting.id }))
        .asSequence().map { it.meeting }.distinctBy { it.id }.take(limit).toList()
}
