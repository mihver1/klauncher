package dev.klauncher

import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class EventDraft(
    val title: String, val times: EventTimes, val location: String, val description: String,
    val destination: EventCalendar? = null,
)

/** Keep private event bodies and edits in memory only while the panel is open. */
internal class CalendarPanel(private val activity: MainActivity, private val ui: Launcher) {
    private var read: Job? = null
    private var fromSchedule = false
    private var initial: EventDraft? = null
    private var awaitingRead = false
    private var permissionRequest: EventDraft? = null
    private var editZone: ZoneId = ZoneOffset.UTC
    var date by mutableStateOf(LocalDate.now()); private set
    var rows by mutableStateOf(emptyList<Meeting>()); private set
    var sources by mutableStateOf(emptyMap<Long, CalendarSource>()); private set
    var index by mutableIntStateOf(0); private set
    var picked by mutableStateOf<Meeting?>(null); private set
    var details by mutableStateOf<EventDetails?>(null); private set
    var destinations by mutableStateOf(emptyList<EventCalendar>()); private set
    var draft by mutableStateOf<EventDraft?>(null); private set
    val modified get() = draft != initial
    var saving by mutableStateOf(false); private set
    var discard by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var problem by mutableStateOf(""); private set
    var scrollStep by mutableIntStateOf(0); private set

    fun open(meeting: Meeting?) {
        date = if (meeting == null) ui.now.toLocalDate() else Instant.ofEpochMilli(meeting.start)
            .atZone(if (meeting.allDay) ZoneOffset.UTC else ui.now.zone).toLocalDate()
        if (meeting == null) showDay() else view(meeting, fromList = false)
    }

    fun close() {
        read?.cancel()
        rows = emptyList()
        sources = emptyMap()
        details = null
        picked = null
        index = 0
        scrollStep = 0
        loading = false
        resetEditor()
    }

    fun showDay() {
        if (draft != null) return
        val previous = picked
        picked = null
        details = null
        loadDay(previous ?: rows.getOrNull(index))
    }

    fun changeDay(delta: Int) {
        if (picked != null || draft != null) return
        date = date.plusDays(delta.toLong())
        rows = emptyList()
        loadDay(null)
    }

    fun today() {
        if (picked != null || draft != null) return
        date = ui.now.toLocalDate()
        rows = emptyList()
        loadDay(null)
    }

    private fun loadDay(prefer: Meeting?) {
        read?.cancel()
        loading = true
        problem = ""
        val now = ui.now
        val day = date
        val filter = ui.prefs.selected
        read = activity.lifecycleScope.launch {
            val schedule = activity.readSchedule(day, now.zone, filter)
            val calendars = if (schedule.allowed) activity.calendarSources() else emptyList()
            ensureActive()
            sources = calendars.associateBy { it.id }
            rows = schedule.meetings
            val same = rows.indexOfFirst { it.id == prefer?.id && it.start == prefer.start }
            val next = if (day != now.toLocalDate()) 0 else rows.indexOfFirst {
                !it.allDay && it.end > now.toInstant().toEpochMilli()
            }
            index = if (same >= 0) same else next.coerceAtLeast(0)
            if (!schedule.allowed) problem = "Нет доступа к календарю"
            loading = false
        }
    }

    fun view(meeting: Meeting, fromList: Boolean = true) {
        if (draft != null) return
        fromSchedule = fromList
        if (fromList) index = rows.indexOf(meeting).coerceAtLeast(0)
        picked = meeting
        details = null
        scrollStep = 0
        loadEvent(meeting)
    }

    private fun loadEvent(meeting: Meeting) {
        read?.cancel()
        problem = ""
        loading = true
        read = activity.lifecycleScope.launch {
            val event = activity.eventDetails(meeting)
            ensureActive()
            details = event
            if (event == null) {
                problem = "Событие недоступно. Проверь синхронизацию и доступ к календарю."
            } else {
                picked = event.meeting
            }
            loading = false
        }
    }

    fun refresh() {
        if (awaitingRead) return
        if (!activity.calendarGranted()) {
            ui.home()
            return
        }
        if (draft != null) return // A refresh must not replace the version being edited.
        val meeting = picked
        if (meeting == null) loadDay(rows.getOrNull(index)) else loadEvent(meeting)
    }

    fun move(delta: Int): Boolean {
        if (draft != null) return false
        if (picked != null) scrollStep += delta
        else if (rows.isNotEmpty()) index = (index + delta).mod(rows.size)
        return true
    }

    fun enter() {
        when {
            draft != null -> return
            picked == null -> rows.getOrNull(index)?.let { view(it) }
            details == null -> refresh()
            else -> edit()
        }
    }

    fun back() {
        when {
            saving -> Unit
            draft != null && modified -> discard = true
            draft != null -> cancelEdit()
            picked != null && fromSchedule -> showDay()
            else -> if (!ui.backToSearch()) ui.home()
        }
    }

    fun create() {
        if (ui.page != Page.CALENDAR || draft != null || awaitingRead) return
        if (!activity.calendarGranted()) {
            awaitingRead = true
            activity.askCalendar()
            return
        }
        read?.cancel()
        picked = null
        details = null
        problem = ""
        val now = ui.now
        editZone = now.zone
        initial = EventDraft("", EventTimes.forNew(date, now), "", "")
        draft = initial
        loading = true
        val selected = ui.prefs.selected
        read = activity.lifecycleScope.launch {
            val choices = activity.writableCalendars(selected)
            ensureActive()
            destinations = choices
            // Do not silently choose one account over another, or lose text typed while loading.
            choices.singleOrNull()?.let { only ->
                initial = initial?.copy(destination = only)
                draft = draft?.copy(destination = only)
            }
            loading = false
        }
    }

    fun readPermissionResult(granted: Boolean) {
        if (!awaitingRead) return
        awaitingRead = false
        if (granted && activity.calendarGranted()) create()
    }

    fun edit() {
        val event = details ?: return
        if (draft != null) return
        event.readOnlyReason?.let { ui.message(it); return }
        read?.cancel()
        loading = false
        editZone = ui.now.zone
        val m = event.meeting
        val times = EventTimes.format(m.start, m.end, m.allDay, editZone)
        initial = EventDraft(event.title, times, event.location, event.description)
        draft = initial
        problem = ""
    }

    fun change(value: EventDraft) {
        if (draft == null || saving) return
        // The IME can still be sending changes from the frame before calendars loaded.
        val only = destinations.singleOrNull()
        draft = if (only != null && value.destination == null) value.copy(destination = only) else value
        problem = ""
    }

    fun keepEditing() { discard = false }

    fun cancelEdit() {
        if (saving) return
        resetEditor()
        refresh()
    }

    private fun resetEditor() {
        awaitingRead = false
        destinations = emptyList()
        permissionRequest = null
        initial = null
        draft = null
        saving = false
        discard = false
        problem = ""
    }

    fun writePermissionResult(granted: Boolean) {
        val pending = permissionRequest ?: return
        permissionRequest = null
        if (pending !== draft) return
        if (granted && activity.calendarWriteGranted()) save()
        else problem = "Нет права на запись. Разреши доступ в настройках приложения или отмени правки."
    }

    fun save() {
        val value = draft ?: return
        if (loading || saving || discard || permissionRequest != null) return
        val event = if (picked == null) null else (details ?: return)
        if (event != null && value == initial) { cancelEdit(); return }
        if (value.title.isBlank() && value.title != event?.title) {
            problem = "Введи название события"
            return
        }
        if (event == null) {
            val target = value.destination
            if (target == null || target !in destinations || ui.prefs.selected?.contains(target.source.id) == false) {
                problem = "Выбери календарь для записи"
                return
            }
        }
        val m = event?.meeting
        val (start, end) = try {
            value.times.parse(m?.start, m?.end, m?.allDay == true, editZone)
        } catch (e: IllegalArgumentException) {
            problem = e.message ?: "Проверь дату и время"
            return
        }
        // Never request write access for viewing, entering the form or an invalid draft.
        if (!activity.calendarWriteGranted()) {
            problem = ""
            permissionRequest = value
            activity.askCalendarWrite()
            return
        }
        saving = true
        problem = ""
        activity.lifecycleScope.launch {
            val result = if (event != null) {
                activity.updateEvent(event, value.title, value.location, value.description, start, end)
            } else {
                activity.insertEvent(requireNotNull(value.destination), value.title, value.location, value.description,
                    start, end, editZone)
            }
            if (draft !== value) {
                if (result == SaveResult.SAVED) ui.refreshDay(ui.now)
                return@launch
            }
            saving = false
            when (result) {
                SaveResult.SAVED -> {
                    resetEditor()
                    picked = m?.copy(start = start, end = end, title = value.title.ifBlank { "Без названия" })
                    val zone = if (m?.allDay == true) ZoneOffset.UTC else ui.now.zone
                    val first = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
                    val last = Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate()
                    if (m == null || date !in first..last) date = first
                    details = null
                    rows = emptyList()
                    ui.refreshDay(ui.now)
                    ui.message(if (m == null) "Событие добавлено в календарь Android"
                        else "Изменения сохранены в календаре Android")
                }
                SaveResult.DENIED -> problem = "Календарь не разрешает запись. Изменения не сохранены."
                SaveResult.CONFLICT -> problem = if (m == null) "Календарь изменился. Отмени создание и выбери его заново."
                    else "Событие изменилось. Отмени правки и открой его заново."
                SaveResult.FAILED -> problem = "Не удалось сохранить. Проверь календарь и повтори."
            }
        }
    }
}
