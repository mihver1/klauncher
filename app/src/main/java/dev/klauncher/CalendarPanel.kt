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
)

/** Keep private event bodies and edits in memory only while the panel is open. */
internal class CalendarPanel(private val activity: MainActivity, private val ui: Launcher) {
    private var read: Job? = null
    private var fromSchedule = false
    private var initial: EventDraft? = null
    private var permissionRequest: EventDraft? = null
    private var editZone: ZoneId = ZoneOffset.UTC
    var date by mutableStateOf(LocalDate.now()); private set
    var rows by mutableStateOf(emptyList<Meeting>()); private set
    var sources by mutableStateOf(emptyMap<Long, CalendarSource>()); private set
    var index by mutableIntStateOf(0); private set
    var picked by mutableStateOf<Meeting?>(null); private set
    var details by mutableStateOf<EventDetails?>(null); private set
    var draft by mutableStateOf<EventDraft?>(null); private set
    var saving by mutableStateOf(false); private set
    var discard by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var problem by mutableStateOf(""); private set
    var scrollStep by mutableIntStateOf(0); private set

    fun open(meeting: Meeting?) {
        date = ui.now.toLocalDate()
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
        if (picked != null) return
        date = date.plusDays(delta.toLong())
        rows = emptyList()
        loadDay(null)
    }

    fun today() {
        if (picked != null) return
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
            draft != null && draft != initial -> discard = true
            draft != null -> cancelEdit()
            picked != null && fromSchedule -> showDay()
            else -> ui.home()
        }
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
        draft = value
        problem = ""
    }

    fun keepEditing() { discard = false }

    fun cancelEdit() {
        if (saving) return
        resetEditor()
        refresh()
    }

    private fun resetEditor() {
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
        val event = details ?: return
        if (saving || discard || permissionRequest != null) return
        if (value == initial) { cancelEdit(); return }
        if (value.title.isBlank() && value.title != event.title) {
            problem = "Введи название события"
            return
        }
        val m = event.meeting
        val (start, end) = try {
            value.times.parse(m.start, m.end, m.allDay, editZone)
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
            val result = activity.updateEvent(event, value.title, value.location, value.description, start, end)
            if (draft !== value) {
                if (result == SaveResult.SAVED) ui.refreshDay(ui.now)
                return@launch
            }
            saving = false
            when (result) {
                SaveResult.SAVED -> {
                    resetEditor()
                    val updated = m.copy(start = start, end = end, title = value.title.ifBlank { "Без названия" })
                    picked = updated
                    val zone = if (m.allDay) ZoneOffset.UTC else ui.now.zone
                    val first = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
                    val last = Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate()
                    if (date !in first..last) date = first
                    details = null
                    rows = emptyList()
                    ui.refreshDay(ui.now)
                    ui.message("Изменения сохранены в календаре Android")
                }
                SaveResult.DENIED -> problem = "Календарь не разрешает запись. Изменения не сохранены."
                SaveResult.CONFLICT -> problem = "Событие изменилось. Отмени правки и открой его заново."
                SaveResult.FAILED -> problem = "Не удалось сохранить. Проверь календарь и повтори."
            }
        }
    }
}
