package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class ToolKind(val command: Command, val prefix: String, val example: String, vararg aliases: String) {
    NOTE(Command.NOTES, "n", "n Купить молоко", "note", "notes", "заметка", "заметки"),
    REMINDER(Command.REMINDERS, "r", "r завтра 10:00 Совещание", "remind", "reminders", "напомни", "напоминания"),
    TIMER(Command.TIMERS, "t", "t 1h30m", "timer", "timers", "таймер", "таймеры"),
    CLIP(Command.SNIPPETS, "clip", "clip", "clipboard", "буфер");

    val prefixes = listOf(prefix, *aliases)
    val timed get() = this == REMINDER || this == TIMER
}

internal fun Entry.Tool.parseTime(now: ZonedDateTime) = parseTimeCommand(argument, kind == ToolKind.TIMER, now)

internal fun Entry.Tool.verb(now: ZonedDateTime): String = when {
    saved != null || argument.isEmpty() -> "Открыть"
    kind == ToolKind.NOTE -> "Сохранить"
    kind == ToolKind.CLIP -> "Найти"
    parseTime(now) == null -> "Пример"
    kind == ToolKind.TIMER -> "Запустить"
    else -> "Напомнить"
}

internal fun TimeCommand.whenLabel(now: ZonedDateTime): String {
    val total = durationSeconds ?: return alarmDate(at, now)
    val units = buildList {
        if (total >= 86400) add("${total / 86400} д")
        if (total / 3600 % 24 > 0) add("${total / 3600 % 24} ч")
        if (total / 60 % 60 > 0) add("${total / 60 % 60} мин")
        if (total % 60 > 0) add("${total % 60} с")
    }
    return "Через ${units.joinToString(" ")}"
}

internal fun countdown(seconds: Long): String {
    val total = seconds.coerceAtLeast(0)
    val time = String.format(Locale.ROOT, "%02d:%02d", total / 60 % 60, total % 60)
    return if (total < 3600) time else String.format(Locale.ROOT, "%02d:", total / 3600) + time
}

private val shortDay = DateTimeFormatter.ofPattern("d MMM", ru)
private val secondsClock = DateTimeFormatter.ofPattern("HH:mm:ss", ru)

internal fun alarmDate(at: ZonedDateTime, now: ZonedDateTime, precise: Boolean = false): String {
    val date = when (at.toLocalDate()) {
        now.toLocalDate() -> "Сегодня"
        now.toLocalDate().plusDays(1) -> "Завтра"
        else -> shortDay.format(at)
    }
    return "$date, ${(if (precise) secondsClock else clockFormat).format(at)}"
}

@Composable
internal fun ToolRow(ui: Launcher, row: Entry.Tool, selected: Boolean, height: Dp) {
    val kind = row.kind
    val saved = row.saved
    val arg = row.argument
    val time = if (kind.timed && arg.isNotBlank()) row.parseTime(ui.now) else null
    val text = when {
        saved != null -> saved.text
        arg.isEmpty() -> kind.command.title
        kind == ToolKind.NOTE -> "Сохранить заметку"
        kind == ToolKind.CLIP -> "Найти в избранном"
        time != null -> time.title
        kind == ToolKind.TIMER -> "Укажи длительность"
        else -> "Укажи время и текст"
    }
    val detail = when {
        saved != null -> if (saved.pinned) "Закреплено" else if (kind == ToolKind.NOTE) "Заметка" else "Фрагмент"
        arg.isEmpty() && kind == ToolKind.CLIP -> "Сохранённые тексты и шаблоны"
        arg.isEmpty() || (kind.timed && time == null) -> "Например: ${kind.example}"
        time != null -> time.whenLabel(ui.now)
        else -> arg
    }
    KeyboardRow(selected, Modifier.clickable { ui.select(row) }, height) {
        if (arg.isNotEmpty() && saved == null && time == null) {
            Label(kind.prefix, 46, Modifier.width(if (kind == ToolKind.CLIP) 160.u else 95.u), mono = true, color = Accent)
        }
        Column(Modifier.weight(1f)) {
            Label(text, 50, medium = selected, lines = if (saved != null || time != null) 2 else 1)
            Label(detail, if (time != null) 45 else 39, Modifier.padding(top = 6.u),
                color = if (time != null || saved?.pinned == true) Accent else Ink)
        }
        Label(if (kind == ToolKind.NOTE && arg.isNotEmpty() && saved == null) "+" else "↵", 46,
            Modifier.padding(start = 22.u), color = if (selected) Accent else Soft)
    }
}
