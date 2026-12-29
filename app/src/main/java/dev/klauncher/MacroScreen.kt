package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction

@Composable
internal fun MacroScreen(ui: Launcher) {
    val panel = ui.macros
    val page = panel.pane
    val title = when (page) {
        MacroPane.LIST -> "Макросы"
        MacroPane.REVIEW -> panel.draft.name
        MacroPane.EDIT -> "Редактор"
        MacroPane.STEP -> "Изменить шаг"
        MacroPane.KIND -> "Действие"
        MacroPane.PICK, MacroPane.VALUE -> panel.kind.title
        MacroPane.NAME -> "Название"
        MacroPane.FILTER -> "Найти приложение"
        MacroPane.BIND -> "Клавиша"
        MacroPane.REPLACE -> "Заменить?"
        MacroPane.DELETE -> "Удалить?"
        MacroPane.DISCARD -> "Сбросить правки?"
    }
    val badge = when (page) {
        MacroPane.LIST -> "${panel.items.size} / $MAX_MACROS"
        MacroPane.EDIT -> "${panel.draft.steps.size} / $MAX_MACRO_STEPS"
        MacroPane.BIND -> ui.profiles.active.title
        else -> ""
    }
    val confirm = when (page) {
        MacroPane.REPLACE -> "${panel.slot?.title} · ${ui.profiles.active.title} · вместо «${panel.slot?.let { ui.power.label(ui.holds[it]) }}»"
        MacroPane.DELETE -> "Клавиши этого макроса освободятся во всех профилях. Созданные заметки, задачи и сигналы останутся."
        MacroPane.DISCARD -> "Несохранённые изменения пропадут."
        else -> null
    }
    val apps = page == MacroPane.PICK && panel.kind == MacroKind.APP
    Column(Modifier.fillMaxSize()) {
        Heading(title, badge, panel::back)
        Rule()
        if (page == MacroPane.BIND) {
            Tabs(listOf("Удержание A–Z", "Shift + A–Z"), if (panel.shift) 1 else 0) {
                if ((it == 1) != panel.shift) panel.tab(1)
            }
        }
        val hint = when {
            panel.problem.isNotEmpty() -> panel.problem
            page == MacroPane.REVIEW -> panel.bindingLabel
            panel.pending != null && (page == MacroPane.LIST || page == MacroPane.EDIT) ->
                "${ui.profiles.active.title} · После сохранения — на ${panel.pending?.title}"
            apps -> panel.filter.ifEmpty { "Только видимые приложения" }
            page == MacroPane.LIST && panel.items.isEmpty() -> "Одно удержание — несколько действий. Пример можно изменить до сохранения."
            else -> ""
        }
        if (hint.isNotEmpty()) {
            Label(hint, 39, Modifier.padding(horizontal = 56.u, vertical = 20.u)
                .semantics { liveRegion = LiveRegionMode.Polite }, if (panel.problem.isEmpty()) Ink else Accent, lines = 3)
            Rule()
        }
        key(page) {
            when {
                panel.editing -> MacroField(panel, title)
                confirm != null -> EmptyPanel(panel.draft.name, confirm, Modifier.weight(1f).verticalScroll(rememberScrollState()))
                else -> {
                    val list = rememberLazyListState()
                    val rows = panel.rows
                    FollowSelection(list, panel.cursor, panel.shift)
                    ResultList(list, slots = if (page == MacroPane.BIND) 6 else 5) { height ->
                        if (rows.isEmpty() && apps) item { EmptyPanel("Ничего не найдено", "Измени фильтр клавишей F") }
                        itemsIndexed(rows) { i, row ->
                            val selected = i == panel.cursor
                            KeyboardRow(selected, Modifier.clickable { panel.pick(page, i, row) }, height) {
                                if (row.note.isNotEmpty()) Label(row.note, 46, Modifier.width(90.u), Accent, mono = true)
                                Column(Modifier.weight(1f)) {
                                    Label(row.label, 49, medium = selected, lines = if (page == MacroPane.REVIEW) 2 else 1)
                                    if (row.detail.isNotEmpty()) Label(row.detail, 38, color = Soft, lines = when (page) {
                                        MacroPane.REVIEW -> Int.MAX_VALUE
                                        MacroPane.LIST -> 2
                                        else -> 1
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
        Tools {
            when (page) {
                MacroPane.LIST -> {
                    Hint("N", "Новый") { panel.key('N') }
                    Hint("F", "Пример") { panel.key('F') }
                    Hint("↵", "Открыть", panel::enter)
                }
                MacroPane.REVIEW -> {
                    Hint("E", "Править") { panel.key('E') }
                    Hint("B", "Клавиша") { panel.key('B') }
                    Hint("R", "Запуск") { panel.key('R') }
                }
                MacroPane.EDIT -> {
                    Hint("Esc", "Назад", panel::back)
                    Hint("A", "Шаг") { panel.key('A') }
                    Hint("S", "Сохранить") { panel.key('S') }
                }
                else -> {
                    Hint("Esc", if (confirm == null) "Назад" else "Отмена", panel::back)
                    if (apps) Hint("F", "Поиск") { panel.key('F') }
                    else if (page == MacroPane.BIND) Hint("Tab", "Слой") { panel.tab(1) }
                    else if (!panel.editing && confirm == null) Hint("J/K", "Список") { panel.move(1) }
                    val verb = when (page) {
                        MacroPane.REPLACE -> "Заменить"
                        MacroPane.DELETE -> "Удалить"
                        MacroPane.DISCARD -> "Сбросить"
                        else -> if (panel.editing) "Готово" else "Выбрать"
                    }
                    Hint("↵", verb, panel::enter)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.MacroField(panel: MacroPanel, label: String) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val hint = when {
        panel.pane == MacroPane.NAME -> "От 1 до 40 знаков. По этому названию макрос будет виден в поиске."
        panel.pane == MacroPane.FILTER -> "Название или часть названия. Оставь пустым для всех приложений."
        panel.kind == MacroKind.NOTE -> "До 512 знаков. Например: Начало работы {date} в {time}. Дата и время подставятся при запуске."
        panel.kind == MacroKind.TASK -> "Название в одну строку. Например: Отправить отчёт {date} в {time}. До 512 знаков после подстановки даты и времени при запуске."
        panel.kind == MacroKind.SITE -> "Домен или ссылка HTTPS без логина и пароля. Откроется во внешнем приложении."
        panel.kind == MacroKind.TIMER -> "Длительность и подпись: 25м Фокус, 1h30m или 45с. Нужны уведомления и точные сигналы."
        else -> "Ближайшее время или интервал и текст: 18:00 Ужин или 10м Чай. Нужны уведомления и точные сигналы."
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(56.u)) {
        BasicTextField(panel.text, panel::change, Modifier.fillMaxWidth().padding(vertical = 26.u)
            .focusRequester(focus).launcherEditor().semantics { contentDescription = label },
            textStyle = TextStyle(color = White, fontSize = 56.t), singleLine = true,
            cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (panel.editing) panel.enter() }),
        )
        Rule()
        Label(hint, 43, Modifier.padding(top = 30.u), Soft, lines = Int.MAX_VALUE)
    }
}
