package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.Instant
import java.time.ZoneId

@Composable
internal fun AlarmScreen(ui: Launcher) {
    val panel = ui.alarms
    Column(Modifier.fillMaxSize()) {
        val draft = panel.pending
        val item = panel.confirming
        when {
            draft != null -> AlarmAccess(ui, draft)
            item != null -> AlarmDetails(ui, item)
            else -> ActiveAlarms(ui)
        }
    }
}

private fun AlarmPanel.deadline(item: ToolAlarm): String {
    val zone = ZoneId.systemDefault()
    val at = Instant.ofEpochMilli(item.atMillis).atZone(zone)
    return alarmDate(at, Instant.ofEpochMilli(now).atZone(zone), precise = timer || at.second != 0)
}

private fun AlarmPanel.remaining(item: ToolAlarm) = countdown((item.atMillis - now + 999) / 1000)

@Composable
private fun ColumnScope.ActiveAlarms(ui: Launcher) {
    val panel = ui.alarms
    val items = panel.items
    Heading(panel.kind.command.title, if (items.isEmpty()) "" else items.size.toString(), ui::back)
    Rule()
    if (items.isNotEmpty() && (!panel.enabled || !panel.exact)) {
        KeyboardRow(false, Modifier.clickable { panel.access() }, 110.u) {
            Label(if (!panel.enabled) "Уведомления отключены" else "Возможна задержка сигнала", 40,
                Modifier.weight(1f), color = Accent)
            Label("A · Настроить", 36, color = Soft)
        }
    }
    val list = rememberLazyListState()
    FollowSelection(list, panel.cursor)
    ResultList(list, slots = 4) { height ->
        if (items.isEmpty()) item {
            EmptyPanel(if (panel.timer) "Нет запущенных таймеров" else "Нет напоминаний",
                if (panel.timer) "Введи t 5m для пяти минут или t 1h30m для полутора часов. После времени можно добавить название."
                else "Напиши r 15m Позвонить или r завтра 10:00 Совещание. В уведомлении можно отложить сигнал на 10 минут.",
                Modifier.clickable { panel.new() })
        }
        itemsIndexed(items, key = { _, alarm -> alarm.id }) { index, alarm ->
            val selected = index == panel.cursor
            KeyboardRow(selected, Modifier.clickable { panel.askCancel(alarm) }, height) {
                Column(Modifier.weight(1f)) {
                    if (panel.timer) {
                        val remaining = panel.remaining(alarm)
                        val large = items.size == 1
                        Label(remaining, if (large) 140 else 68, color = if (selected) Accent else White,
                            spacing = -2f, mono = true)
                        Label("${alarm.title}  ·  ${panel.deadline(alarm)}", 40, color = Ink, lines = 2)
                    } else {
                        Label(panel.deadline(alarm), 41, color = if (selected) Accent else Soft)
                        Label(alarm.title, 52, Modifier.padding(top = 6.u), medium = selected, lines = 2)
                    }
                }
            }
        }
    }
    Tools {
        Hint("Esc", "Назад", ui::back)
        Hint("N", if (panel.timer) "Новый" else "Создать", panel::new)
        if (items.isNotEmpty()) Hint("↵", "Открыть", panel::enter)
    }
}

@Composable
private fun ColumnScope.AlarmAccess(ui: Launcher, draft: TimeCommand) {
    val panel = ui.alarms
    val start = if (panel.timer) "Запустить таймер" else "Создать напоминание"
    val heading = if (!panel.enabled) "Уведомления" else if (!panel.exact) "Точность" else panel.kind.command.title
    Heading(heading, onClick = ui::back)
    Rule()
    val summary = when {
        !panel.enabled -> "Разреши KLauncher присылать сигналы. Для этого не нужен доступ Hub к чужим уведомлениям."
        !panel.exact -> "Без доступа «Будильники и напоминания» Android может задержать сигнал. После настройки вернись и подтверди запуск."
        else -> "Всё готово. Проверь время и подтверди."
    }
    val action = when {
        !panel.enabled -> "Разрешить уведомления"
        !panel.exact -> "Настроить точное время"
        else -> start
    }
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 56.u, vertical = 32.u)) {
        Label(draft.whenLabel(ui.dayClock()), 49, color = Accent)
        Label(draft.title, 54, Modifier.padding(vertical = 16.u), medium = true, lines = 2)
        Label(summary, 42, color = Ink, lines = Int.MAX_VALUE)
    }
    Rule()
    KeyboardRow(panel.cursor == 0, Modifier.clickable { panel.choose(0) }) {
        Label(action, 49, medium = panel.cursor == 0)
    }
    if (panel.enabled && !panel.exact) {
        KeyboardRow(panel.cursor == 1, Modifier.clickable { panel.choose(1) }) {
            Label("Запустить без гарантии точности", 48, medium = panel.cursor == 1, lines = 2)
        }
    }
    Tools {
        Hint("Esc", "Изменить", ui::back)
        Hint("↵", "Выбрать", panel::enter)
    }
}

@Composable
private fun ColumnScope.AlarmDetails(ui: Launcher, item: ToolAlarm) {
    val panel = ui.alarms
    Heading(if (panel.timer) "Таймер" else "Напоминание", onClick = ui::back)
    Rule()
    val scroll = rememberScrollState()
    var previous by remember { mutableIntStateOf(panel.scrollStep) }
    LaunchedEffect(panel.scrollStep) {
        val delta = panel.scrollStep - previous
        previous = panel.scrollStep
        if (delta != 0) scroll.scrollBy(delta * scroll.viewportSize * .75f)
    }
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(56.u)) {
        if (panel.timer) Label(panel.remaining(item), 117, mono = true, color = Accent)
        Label(panel.deadline(item), 55, color = if (panel.timer) Ink else Accent)
        Label(item.title, 57, Modifier.padding(top = 30.u), medium = true, lines = Int.MAX_VALUE)
    }
    Tools {
        Hint("Esc", "Назад", ui::back)
        Hint("↵", if (panel.timer) "Остановить" else "Отменить сигнал", panel::enter)
    }
}
