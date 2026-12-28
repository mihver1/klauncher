package dev.klauncher

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun EventEditor(ui: Launcher, meeting: Meeting?, draft: EventDraft) {
    val panel = ui.planner
    val allDay = meeting?.allDay == true
    val unavailable = meeting == null && !panel.loading && panel.destinations.isEmpty()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxSize()) {
        Heading(if (meeting == null) "Новое событие" else "Изменить",
            if (allDay) "Весь день" else "Время телефона", ui::back)
        Rule()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 56.u)) {
            EditorField("Название", draft.title, !panel.saving, Modifier.focusRequester(focus)) {
                panel.change(draft.copy(title = it))
            }
            if (meeting == null) DestinationField(panel, draft)
            fun setFrom(value: String) = panel.change(draft.copy(times = draft.times.copy(from = value)))
            fun setUntil(value: String) = panel.change(draft.copy(times = draft.times.copy(until = value)))
            EditorField("Начало", draft.times.from, !panel.saving, allDay = allDay, change = ::setFrom)
            EditorField("Конец", draft.times.until, !panel.saving, allDay = allDay, change = ::setUntil)
            EditorField("Место", draft.location, !panel.saving) { panel.change(draft.copy(location = it)) }
            EditorField("Описание", draft.description, !panel.saving, multiline = true) {
                panel.change(draft.copy(description = it))
            }
            val help = if (allDay) "Обе даты включительно. Нажми «…», чтобы выбрать дату."
                else "ДД.ММ.ГГГГ ЧЧ:ММ или нажми «…» для выбора."
            Label(help, 36, Modifier.padding(vertical = 28.u), color = Soft, lines = 3)
        }
        val problem = if (unavailable) "Нет календарей для записи. Проверь источники и права: Настройки → Календари."
            else panel.problem
        if (problem.isNotBlank()) {
            Label(problem, 40, Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 16.u),
                color = Accent, lines = 3)
        }
        Tools {
            if (panel.saving) Label("Сохраняю…", 42, color = Accent)
            else {
                Hint("Esc", "Отмена", ui::back)
                if (unavailable && !panel.modified) {
                    TextButton(onClick = { if (!panel.modified) ui.showPreferences(Section.CALENDARS) }) {
                        Label("Календари", 40, color = Accent)
                    }
                } else if (!unavailable && !panel.loading) Hint("⇧↵", "Сохранить", panel::save)
            }
        }
    }
    if (panel.discard) AlertDialog(
        onDismissRequest = panel::keepEditing, containerColor = Color(0xFF1B1D1D),
        title = { Label(if (meeting == null) "Отменить создание?" else "Отменить правки?", 54, medium = true, lines = 2) },
        text = { Label(if (meeting == null) "Событие не будет создано." else "Событие в календаре не изменится.",
            43, color = Ink, lines = 3) },
        confirmButton = {
            TextButton(onClick = panel::cancelEdit) { Label("Не сохранять", 43, color = Accent) }
        },
        dismissButton = {
            TextButton(onClick = panel::keepEditing) { Label("Продолжить", 43) }
        },
    )
}

@Composable
private fun DestinationField(panel: CalendarPanel, draft: EventDraft) {
    val choices = panel.destinations
    var choosing by remember { mutableStateOf(false) }
    val current = draft.destination?.source
    Row(Modifier.fillMaxWidth().heightIn(min = 122.u).clickable(enabled = !panel.saving && choices.size > 1) {
        choosing = true
    }, verticalAlignment = Alignment.CenterVertically) {
        Label("Календарь", 39, Modifier.width(242.u), color = Soft)
        if (current != null) {
            Column(Modifier.weight(1f)) { CalendarName(current) }
        } else {
            val text = when {
                panel.loading -> "Загружаю…"
                choices.isEmpty() -> "Нет доступных"
                else -> "Выбери календарь"
            }
            Label(text, 44, Modifier.weight(1f), color = Accent)
        }
        if (choices.size > 1) Label("…", 58, color = Accent)
    }
    Rule()
    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false }, containerColor = Color(0xFF1B1D1D),
        title = { Label("Куда сохранить?", 54, medium = true) },
        text = {
            Column(Modifier.heightIn(max = 560.u).verticalScroll(rememberScrollState())) {
                choices.forEach { calendar ->
                    Column(Modifier.fillMaxWidth().clickable {
                        panel.change(draft.copy(destination = calendar))
                        choosing = false
                    }.padding(vertical = 22.u)) { CalendarName(calendar.source) }
                    Rule()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choosing = false }) { Label("Отмена", 43, color = Accent) }
        },
    )
}

@Composable
private fun CalendarName(source: CalendarSource) {
    Label(source.label(), 44, lines = 2)
    if (source.account.isNotBlank() && source.account != source.name) Label(source.account, 36, color = Soft, lines = 2)
}

@Composable
private fun EditorField(
    label: String, value: String, enabled: Boolean, modifier: Modifier = Modifier,
    multiline: Boolean = false, allDay: Boolean? = null, change: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 122.u), verticalAlignment = Alignment.CenterVertically) {
        Label(label, 39, Modifier.width(242.u), color = if (focused) Accent else Soft)
        BasicTextField(
            value = value, onValueChange = change, enabled = enabled,
            modifier = modifier.weight(1f).launcherEditor().onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label }.padding(vertical = 23.u),
            singleLine = !multiline, maxLines = if (multiline) 6 else 1,
            textStyle = TextStyle(color = White, fontSize = 48.t, lineHeight = 56.t),
            cursorBrush = SolidColor(Accent),
            keyboardOptions = if (multiline) KeyboardOptions.Default else KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) }),
            decorationBox = { input -> Box {
                if (value.isEmpty() && !focused) Label("—", 48, color = Soft)
                input()
            } },
        )
        if (allDay != null) PickTime(label, value, allDay, enabled, change)
    }
    Rule()
}

private val inputDate = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT)
private val inputTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** Platform pickers are optional: hardware users can always edit the full text directly. */
@Composable
private fun PickTime(label: String, value: String, allDay: Boolean, enabled: Boolean, change: (String) -> Unit) {
    val context = LocalContext.current
    var selecting by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<LocalDate?>(null) }
    val notify by rememberUpdatedState(change)
    Box(Modifier.size(114.u).clickable(enabled = enabled) { selecting = true }
        .semantics { contentDescription = "Выбрать: $label" }, contentAlignment = Alignment.Center) {
        Label("…", 58, color = Accent)
    }
    if (!selecting) return
    DisposableEffect(chosen) {
        val day = chosen
        fun close() { selecting = false; chosen = null }
        val dialog = if (day == null) {
            val date = runCatching { LocalDate.parse(value.substringBefore(' '), inputDate) }.getOrNull() ?: LocalDate.now()
            DatePickerDialog(context, { _, year, month, dayOfMonth ->
                val result = LocalDate.of(year, month + 1, dayOfMonth)
                if (allDay) { notify(inputDate.format(result)); close() } else chosen = result
            }, date.year, date.monthValue - 1, date.dayOfMonth)
        } else {
            val time = runCatching { LocalTime.parse(value.substringAfter(' '), inputTime) }.getOrNull() ?: LocalTime.NOON
            TimePickerDialog(context, { _, hour, minute ->
                notify("${inputDate.format(day)} ${inputTime.format(LocalTime.of(hour, minute))}")
                close()
            }, time.hour, time.minute, true)
        }
        dialog.setOnCancelListener { close() }
        dialog.show()
        onDispose { dialog.dismiss() }
    }
}
