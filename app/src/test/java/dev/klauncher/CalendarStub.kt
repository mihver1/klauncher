package dev.klauncher

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.core.content.contentValuesOf
import java.time.Duration
import java.time.ZonedDateTime

/** Use in-memory SQLite so the actual projection, selection, arguments and sort are exercised. */
internal class CalendarStub(private val now: ZonedDateTime) : ContentProvider() {
    private val db = SQLiteDatabase.create(null)
    var failure: RuntimeException? = null
    var attendeeFailure: RuntimeException? = null
    var beforeUpdate: (() -> Unit)? = null
    var lastUpdate: ContentValues? = null
        private set

    override fun onCreate(): Boolean {
        db.execSQL(
            "CREATE TABLE calendars (${Calendars._ID} INTEGER PRIMARY KEY, ${Calendars.CALENDAR_DISPLAY_NAME} TEXT, " +
                "${Calendars.ACCOUNT_NAME} TEXT, ${Calendars.ACCOUNT_TYPE} TEXT, ${Calendars.VISIBLE} INTEGER, " +
                "${Calendars.CALENDAR_ACCESS_LEVEL} INTEGER, ${Calendars.OWNER_ACCOUNT} TEXT)",
        )
        db.execSQL(
            "CREATE TABLE events (${Events._ID} INTEGER PRIMARY KEY, ${Events.CALENDAR_ID} INTEGER, " +
                "${Events.DTSTART} INTEGER, ${Events.DTEND} INTEGER, ${Events.TITLE} TEXT, " +
                "${Events.EVENT_LOCATION} TEXT, ${Events.DESCRIPTION} TEXT, ${Events.ALL_DAY} INTEGER, " +
                "${Events.STATUS} INTEGER, ${Events.DELETED} INTEGER DEFAULT 0, ${Events.EVENT_TIMEZONE} TEXT, " +
                "${Events.EVENT_END_TIMEZONE} TEXT, ${Events.DURATION} TEXT, ${Events.RRULE} TEXT, " +
                "${Events.RDATE} TEXT, ${Events.EXRULE} TEXT, ${Events.EXDATE} TEXT, ${Events.ORIGINAL_ID} INTEGER, " +
                "${Events.ORIGINAL_SYNC_ID} TEXT, ${Events.ORIGINAL_INSTANCE_TIME} INTEGER, " +
                "${Events.ORIGINAL_ALL_DAY} INTEGER DEFAULT 0, ${Events.ORGANIZER} TEXT, ${Events.IS_ORGANIZER} INTEGER, " +
                "${Events.HAS_ATTENDEE_DATA} INTEGER DEFAULT 1, ${Events.SELF_ATTENDEE_STATUS} INTEGER DEFAULT 0, " +
                "${Events.HAS_ALARM} INTEGER DEFAULT 1, ${Events._SYNC_ID} TEXT)",
        )
        db.execSQL("CREATE TABLE attendees (${Attendees.EVENT_ID} INTEGER)")
        // Reflect edits immediately in subsequent dashboard and day queries.
        db.execSQL(
            "CREATE VIEW instances AS SELECT ${Events._ID} AS ${Instances.EVENT_ID}, ${Events.CALENDAR_ID}, " +
                "${Events.DTSTART} AS ${Instances.BEGIN}, ${Events.DTEND} AS ${Instances.END}, " +
                "${Events.TITLE}, ${Events.ALL_DAY}, ${Events.STATUS} FROM events WHERE ${Events.DELETED} = 0",
        )
        source(1, "Общий", "cloud", "com.google")
        source(2, "Работа", "work", "at.bitfire.davdroid")
        source(3, "Скрытый", "cloud", "com.google", visible = false)
        event(1, now.minusMinutes(120), "Завершено")
        event(1, now.plusMinutes(28), "Дизайн-ревью")
        event(2, now.plusMinutes(178), "Стоматолог", location = "Кабинет 12", description = "Взять снимок")
        event(1, now.plusMinutes(268), "Ужин с Аней")
        event(2, now.plusMinutes(1500), "Завтра")
        return true
    }

    fun source(
        id: Long, name: String, account: String, type: String, visible: Boolean = true,
        access: Int = Calendars.CAL_ACCESS_EDITOR,
    ) {
        val values = arrayOf<Any>(id, name, account, type, if (visible) 1 else 0, access, account)
        db.execSQL("INSERT INTO calendars VALUES (?, ?, ?, ?, ?, ?, ?)", values)
    }

    fun event(
        calendar: Long, start: ZonedDateTime, title: String, end: ZonedDateTime = start.plusMinutes(15),
        allDay: Boolean = false, status: Int? = null, location: String? = null, description: String? = null,
        id: Long = Duration.between(now, start).toMinutes(),
    ) {
        db.insertOrThrow("events", null, contentValuesOf(
            Events._ID to id, Events.CALENDAR_ID to calendar, Events.TITLE to title,
            Events.DTSTART to start.toInstant().toEpochMilli(), Events.DTEND to end.toInstant().toEpochMilli(),
            Events.ALL_DAY to if (allDay) 1 else 0, Events.STATUS to status, Events.EVENT_TIMEZONE to start.zone.id,
            Events.EVENT_LOCATION to location, Events.DESCRIPTION to description, Events._SYNC_ID to "remote-$id",
        ))
    }

    fun changeEvent(id: Long, vararg fields: Pair<String, Any?>) {
        check(db.update("events", contentValuesOf(*fields), "${Events._ID} = ?", arrayOf("$id")) == 1)
    }

    fun changeSource(id: Long, vararg fields: Pair<String, Any?>) {
        check(db.update("calendars", contentValuesOf(*fields), "${Calendars._ID} = ?", arrayOf("$id")) == 1)
    }

    fun attendee(eventId: Long) {
        db.execSQL("INSERT INTO attendees VALUES (?)", arrayOf<Any>(eventId))
    }

    override fun shutdown() = db.close()
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
        require(uri == Events.CONTENT_URI)
        beforeUpdate?.invoke()
        lastUpdate = ContentValues(requireNotNull(values))
        return db.update("events", values, selection, args)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?,
    ): Cursor {
        failure?.let { throw it }
        if (uri == Calendars.CONTENT_URI) return db.query("calendars", projection, selection, args, null, null, sort)
        if (uri == Events.CONTENT_URI) return db.query("events", projection, selection, args, null, null, sort)
        if (uri == Attendees.CONTENT_URI) {
            attendeeFailure?.let { throw it }
            return db.query("attendees", projection, selection, args, null, null, sort)
        }
        require(uri.toString().startsWith("${Instances.CONTENT_URI}/"))
        val (from, to) = uri.pathSegments.takeLast(2)
        val table = "instances JOIN calendars ON ${Events.CALENDAR_ID} = ${Calendars._ID}"
        val bounds = "${Instances.BEGIN} <= ? AND ${Instances.END} >= ?"
        val params = arrayOf(to, from, *args.orEmpty())
        return db.query(table, projection, "$bounds AND ($selection)", params, null, null, sort)
    }
}
