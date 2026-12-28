package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val dayFormat = DateTimeFormatter.ofPattern("d MMMM yyyy", ru)
private val dayWithWeekday = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", ru)
private val shortDate = DateTimeFormatter.ofPattern("d MMM", ru)

private fun LocalDate.heading() = dayWithWeekday.format(this).replaceFirstChar { it.titlecase(ru) }

internal fun CalendarSource.label() = when (type) {
    "at.bitfire.davdroid" -> "$name · DAVx⁵"
    "com.google" -> "$name · Google"
    else -> name
}

@Composable
internal fun CalendarScreen(ui: Launcher) {
    val panel = ui.planner
    val meeting = panel.picked
    val draft = panel.draft
    when {
        draft != null -> EventEditor(ui, meeting, draft)
        meeting != null -> key(meeting.id, meeting.start) { EventCard(ui, meeting) }
        else -> DayList(ui)
    }
}

@Composable
private fun DayList(ui: Launcher) {
    val panel = ui.planner
    val day = panel.date
    val now = ui.now
    val events = panel.rows
    val name = when (day) {
        now.toLocalDate() -> "Сегодня"
        now.toLocalDate().plusDays(1) -> "Завтра"
        now.toLocalDate().minusDays(1) -> "Вчера"
        else -> "Календарь"
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 56.u, end = 27.u, top = 16.u, bottom = 26.u),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClick = ui::back)) {
                Label(name, 83, medium = true, spacing = -2f)
                Label(day.heading(), 40, color = Soft)
            }
            DayArrow(-1, panel)
            DayArrow(1, panel)
        }
        Rule()
        val list = rememberLazyListState()
        FollowSelection(list, if (events.isEmpty()) -1 else panel.index, day)
        LazyColumn(Modifier.weight(1f), list) {
            if (events.isEmpty()) item {
                when {
                    panel.loading -> NoteLine("Загружаю…")
                    panel.problem.isNotEmpty() -> NoteLine(panel.problem)
                    ui.prefs.selected?.isEmpty() == true -> EmptyPanel("Календари не выбраны",
                        "Коснись здесь, чтобы выбрать источники.", Modifier.clickable { ui.showPreferences(Section.CALENDARS) })
                    else -> EmptyPanel("Нет событий", "Листай дни клавишами H и L или стрелками вверху.")
                }
            }
            itemsIndexed(events) { index, item ->
                val selected = index == panel.index
                val source = panel.sources[item.calendarId]
                val past = !item.allDay && item.end <= now.toInstant().toEpochMilli()
                val from = Instant.ofEpochMilli(item.start).atZone(now.zone)
                val to = Instant.ofEpochMilli(item.end).atZone(now.zone)
                KeyboardRow(selected, Modifier.clickable { panel.view(item) }, height = 164.u) {
                    Column(Modifier.width(205.u)) {
                        val begin = when {
                            item.allDay -> "День"
                            from.toLocalDate() < day -> "раньше"
                            else -> clockFormat.format(from)
                        }
                        Label(begin, 47, color = if (selected) Accent else if (past) Soft else White, mono = true)
                        if (!item.allDay) {
                            val end = if (to.toLocalDate() > day) "позже" else clockFormat.format(to)
                            Label(end, 38, color = Soft, mono = true)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Label(item.title, 53, color = if (past && !selected) Soft else White, medium = selected)
                        if (source != null) Label(source.label(), 39, Modifier.padding(top = 5.u), color = Soft)
                    }
                }
            }
        }
        Tools {
            Hint("Esc", "Назад", ui::back)
            if (day != now.toLocalDate()) Hint("T", "Сегодня", panel::today)
            else Hint("H/L", "Дни") { panel.changeDay(1) }
            Hint("N", "Создать", panel::create)
            if (events.isNotEmpty()) Hint("↵", "Открыть", ui::enter)
        }
    }
}

@Composable
private fun DayArrow(delta: Int, panel: CalendarPanel) {
    Box(Modifier.size(138.u).clickable { panel.changeDay(delta) }.semantics {
        contentDescription = if (delta < 0) "Предыдущий день" else "Следующий день"
    }, contentAlignment = Alignment.Center) {
        Label(if (delta < 0) "‹" else "›", 93, color = Accent)
    }
}

@Composable
private fun NoteLine(text: String) {
    Label(text, 46, Modifier.padding(56.u), color = Ink, lines = Int.MAX_VALUE)
}

@Composable
private fun EventCard(ui: Launcher, meeting: Meeting) {
    val panel = ui.planner
    val details = panel.details
    val scroll = rememberScrollState()
    val stepPx = with(LocalDensity.current) { 285.u.toPx() }
    var previous by remember { mutableIntStateOf(panel.scrollStep) }
    LaunchedEffect(panel.scrollStep) {
        val delta = panel.scrollStep - previous
        previous = panel.scrollStep
        if (delta != 0) scroll.scrollBy(delta * stepPx)
    }
    Column(Modifier.fillMaxSize()) {
        Heading("Событие", if (details?.readOnlyReason != null) "Только чтение" else "", ui::back)
        Rule()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            when {
                details != null -> EventInfo(details, ui.now.zone)
                panel.loading -> NoteLine("Загружаю…")
                else -> {
                    val time = EventTimes.format(meeting.start, meeting.end, meeting.allDay, ui.now.zone)
                    val interval = if (meeting.allDay && time.from == time.until) time.from else "${time.from} — ${time.until}"
                    EmptyPanel(meeting.title, "$interval\n${panel.problem}")
                }
            }
        }
        Tools {
            Hint("Esc", "Назад", ui::back)
            Hint("D", "День", panel::showDay)
            Hint("N", "Создать", panel::create)
            if (details != null && details.readOnlyReason == null) Hint("E", "Изменить", panel::edit)
            if (details == null && !panel.loading) Hint("R", "Обновить", panel::refresh)
        }
    }
}

@Composable
private fun EventInfo(details: EventDetails, zone: ZoneId) {
    val m = details.meeting
    val eventZone = if (m.allDay) ZoneOffset.UTC else zone
    val start = Instant.ofEpochMilli(m.start).atZone(eventZone)
    val end = Instant.ofEpochMilli(m.end).atZone(eventZone)
    val lastDay = if (m.allDay) end.toLocalDate().minusDays(1) else end.toLocalDate()
    val sameDay = lastDay == start.toLocalDate()
    val day = if (sameDay) start.toLocalDate().heading()
        else "${dayFormat.format(start)} — ${dayFormat.format(lastDay)}"
    val time = when {
        m.allDay -> "Весь день"
        sameDay -> "${clockFormat.format(start)} — ${clockFormat.format(end)}"
        else -> "${shortDate.format(start)} ${clockFormat.format(start)} → ${shortDate.format(end)} ${clockFormat.format(end)}"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 30.u)) {
        Label(time, if (sameDay || m.allDay) 72 else 51, color = Accent, medium = true, lines = 2)
        Label(day, 42, Modifier.padding(top = 5.u), color = Ink, lines = 2)
        SelectionContainer {
            Label(details.title.ifBlank { "Без названия" }, 70, Modifier.padding(top = 38.u, bottom = 16.u),
                medium = true, spacing = -1.3f, lines = Int.MAX_VALUE)
        }
        if (details.location.isNotBlank()) SelectionContainer {
            Label(details.location, 48, Modifier.padding(bottom = 12.u), color = Ink, lines = Int.MAX_VALUE)
        }
        Spacer(Modifier.height(26.u))
        Rule()
        val source = details.source
        Label(source.label(), 45, Modifier.padding(top = 25.u), medium = true, lines = 2)
        if (source.account.isNotBlank() && source.account != source.name) {
            Label(source.account, 40, Modifier.padding(top = 3.u), color = Soft, lines = 2)
        }
        details.readOnlyReason?.let {
            Label(it, 39, Modifier.padding(top = 19.u), color = Soft, lines = Int.MAX_VALUE)
        }
        if (details.description.isNotBlank()) {
            Spacer(Modifier.height(31.u))
            Rule()
            SelectionContainer {
                Label(details.description, 46, Modifier.padding(vertical = 30.u), color = Ink, lines = Int.MAX_VALUE)
            }
        }
    }
}
