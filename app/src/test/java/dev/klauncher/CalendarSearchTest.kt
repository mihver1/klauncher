package dev.klauncher

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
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
class CalendarSearchTest {
    private val now = ZonedDateTime.parse("2026-11-01T20:30:00-08:00[America/Los_Angeles]")
    private val words = listOf("отчет")
    private lateinit var app: Application
    private lateinit var provider: SearchCalendarProvider

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        provider = SearchCalendarProvider()
        provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY; exported = true })
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
    }

    @After fun close() = provider.shutdown()

    @Test fun emptyInputOptOutAndDeniedAccessSkipTheProvider() = runBlocking {
        assertTrue(app.searchMeetings(emptyList(), now, null).isEmpty())
        assertTrue(app.searchMeetings(words, now, emptySet()).isEmpty())
        assertTrue(app.searchMeetings(words, now, null, 0).isEmpty())
        shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR)
        assertTrue(app.searchMeetings(words, now, null).isEmpty())
        assertNull(provider.uri)
    }

    @Test fun titleMatchingIsLocalAndRespectsVisibilityStatusAndSourceChoice() = runBlocking {
        val title = "Квартальный ОТЧЁТ"
        provider.add(1, now, title, visible = false)
        provider.add(2, now, title, status = Events.STATUS_CANCELED)
        provider.add(3, now, title, calendar = 2)
        provider.add(4, now, title, calendar = 1, status = Events.STATUS_CONFIRMED)
        provider.add(5, now, "Отчёт команды")
        provider.add(6, now, null)
        val terms = listOf("отчет", "квартал")
        assertEquals(listOf(3L, 4L), app.searchMeetings(terms, now, null).map { it.id })
        assertEquals(3L, app.searchMeetings(terms, now, setOf(2L)).single().id)
        assertNotSame(Thread.currentThread(), provider.thread)
        assertEquals(listOf("1", Events.STATUS_CANCELED.toString(), "2"), provider.arguments)
        assertFalse(provider.request.contains("отчет"))
        assertFalse(provider.request.contains("квартал"))
        assertTrue(requireNotNull(provider.cursor).isClosed)
    }

    @Test fun closestOccurrencePerSeriesThenRecentlyEndedMeetingsBeforeTruncation() = runBlocking {
        provider.add(1, now.minusHours(2))
        provider.add(1, now.plusDays(2))
        provider.add(1, now.plusMinutes(25))
        provider.add(2, now.plusMinutes(30))
        provider.add(3, now.minusHours(1))
        provider.add(4, now.minusHours(4))
        provider.add(5, now.minusMinutes(5)) // Ongoing.
        provider.add(6, now.minusDays(1))
        val hits = app.searchMeetings(words, now, null)
        assertEquals(listOf(5L, 1L, 2L, 3L, 4L), hits.map { it.id })
        assertEquals(now.plusMinutes(25).millis(), hits[1].start)
        assertEquals(hits.take(3), app.searchMeetings(words, now, null, 3))
    }

    @Test fun localDateWindowIncludesBothEndsAndExcludesJustTouchingEvents() = runBlocking {
        val first = now.toLocalDate().minusDays(30)
        val afterLast = now.toLocalDate().plusDays(91)
        val from = first.atStartOfDay(now.zone)
        val until = afterLast.atStartOfDay(now.zone)
        val utcStart = first.atStartOfDay(ZoneOffset.UTC)
        val utcEnd = afterLast.atStartOfDay(ZoneOffset.UTC)
        provider.add(1, from.minusMinutes(10), end = from)
        provider.add(2, from.minusMinutes(1))
        provider.add(3, until.minusMinutes(1))
        provider.add(4, until)
        provider.add(5, utcStart.minusDays(1), allDay = true)
        provider.add(6, utcStart, allDay = true)
        provider.add(7, utcEnd.minusDays(1), allDay = true)
        provider.add(8, utcEnd, allDay = true)
        val hits = app.searchMeetings(words, now, null, limit = 10)
        assertEquals(setOf(2L, 3L, 6L, 7L), hits.map { it.id }.toSet())
        assertEquals(listOf(utcStart.millis(), until.millis()), provider.bounds())
        val east = now.withZoneSameLocal(ZoneOffset.ofHours(3))
        app.searchMeetings(words, east, null)
        assertEquals(listOf(first.atStartOfDay(east.zone).millis(), utcEnd.millis()), provider.bounds())
    }

    @Test fun allDayRankingUsesTheLocalDayButPreservesTheStoredUtcOccurrence() = runBlocking {
        // Already tomorrow in UTC. Today is still ongoing and tomorrow comes after the timed hit.
        val utc = now.toLocalDate().atStartOfDay(ZoneOffset.UTC)
        provider.add(1, utc, allDay = true)
        provider.add(2, now.plusMinutes(30))
        provider.add(3, utc.plusDays(1), allDay = true)
        provider.add(4, now.minusHours(1))
        val hits = app.searchMeetings(words, now, null)
        assertEquals(listOf(1L, 2L, 3L, 4L), hits.map { it.id })
        assertEquals(utc.millis(), hits.first().start)
        assertEquals(utc.plusDays(1).millis(), hits.first().end)
    }

    @Test fun providerFailuresAndRevocationDuringQueryDiscardResults() = runBlocking {
        provider.add(1, now)
        provider.beforeQuery = { throw SecurityException() }
        assertTrue(app.searchMeetings(words, now, null).isEmpty())
        provider.beforeQuery = { throw IllegalStateException() }
        assertTrue(app.searchMeetings(words, now, null).isEmpty())
        provider.beforeQuery = { shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR) }
        assertTrue(app.searchMeetings(words, now, null).isEmpty())
        assertTrue(requireNotNull(provider.cursor).isClosed)
    }

    @Test fun supersededSearchCancelsProviderOperation() = runBlocking {
        val search = async(start = CoroutineStart.LAZY) { app.searchMeetings(words, now, null) }
        provider.beforeQuery = { search.cancel() }
        search.join()
        assertTrue(search.isCancelled)
        assertTrue(requireNotNull(provider.signal).isCanceled)
    }
}

private fun ZonedDateTime.millis() = toInstant().toEpochMilli()

/** Execute the real selection and projection. Deliberately return rows outside the requested dates. */
private class SearchCalendarProvider : ContentProvider() {
    private val db = SQLiteDatabase.create(null)
    var uri: Uri? = null
    var arguments = emptyList<String>()
    var request = ""
    var thread: Thread? = null
    var beforeQuery: (() -> Unit)? = null
    var signal: CancellationSignal? = null
    var cursor: Cursor? = null

    override fun onCreate(): Boolean {
        db.execSQL(
            "CREATE TABLE meetings (${Instances.EVENT_ID} INTEGER, ${Instances.BEGIN} INTEGER, " +
                "${Instances.END} INTEGER, ${Events.TITLE} TEXT, ${Events.ALL_DAY} INTEGER, " +
                "${Events.CALENDAR_ID} INTEGER, ${Calendars.VISIBLE} INTEGER, ${Events.STATUS} INTEGER)",
        )
        return true
    }

    fun add(
        id: Long, start: ZonedDateTime, title: String? = "Отчёт", calendar: Long = 1, visible: Boolean = true,
        status: Int? = null, allDay: Boolean = false,
        end: ZonedDateTime = if (allDay) start.plusDays(1) else start.plusMinutes(10),
    ) {
        db.execSQL("INSERT INTO meetings VALUES (?, ?, ?, ?, ?, ?, ?, ?)", arrayOf<Any?>(
            id, start.millis(), end.millis(), title, if (allDay) 1 else 0, calendar, if (visible) 1 else 0, status,
        ))
    }

    fun bounds() = requireNotNull(uri).pathSegments.takeLast(2).map(String::toLong)

    override fun shutdown() = db.close()
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?,
        cancellationSignal: CancellationSignal?,
    ): Cursor {
        signal = cancellationSignal
        return query(uri, projection, selection, args, sort)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?,
    ): Cursor {
        require(uri.toString().startsWith("${Instances.CONTENT_URI}/"))
        this.uri = uri
        thread = Thread.currentThread()
        arguments = args.orEmpty().toList()
        request = "$uri ${projection.contentToString()} $selection $arguments $sort"
        beforeQuery?.invoke()
        return db.query("meetings", projection, selection, args, null, null, sort).also { cursor = it }
    }
}
