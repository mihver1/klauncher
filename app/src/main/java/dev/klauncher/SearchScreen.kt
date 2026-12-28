package dev.klauncher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue

@Composable
internal fun SearchScreen(ui: Launcher) {
    val rows = ui.results
    val active = rows.getOrNull(ui.cursor) as? Entry.Quick
    val list = rememberLazyListState()
    FollowSelection(list, ui.cursor, ui.query to ui.searchTab)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 56.u).heightIn(min = 152.u),
            verticalAlignment = Alignment.CenterVertically) {
            QueryField(ui, Modifier.weight(1f))
            Label(ui.assigning?.let { "Удержание $it" } ?: "Найдено: ${rows.size}", 38,
                Modifier.padding(start = 16.u), color = Soft)
        }
        if (ui.assigning == null) {
            Tabs(SearchTab.entries.map { it.label }, ui.searchTab.ordinal) { ui.changeSearchTab(SearchTab.entries[it]) }
        } else {
            val old = ui.assigning?.let(ui::bound)
            Label(old?.let { "Вместо ${it.label}" } ?: "Выбери приложение", 42,
                Modifier.padding(horizontal = 56.u, vertical = 24.u), color = Ink)
            Rule()
        }
        ResultList(list, slots = 5) { rowHeight ->
            if (rows.isEmpty()) item {
                if (ui.ready) EmptyPanel("Ничего не найдено", "Удали букву или попробуй другое название.")
                else EmptyPanel("Загрузка…", "Собираю список приложений")
            }
            itemsIndexed(rows, key = { _, entry -> entry.index.id }) { i, row ->
                val selected = i == ui.cursor
                if (row is Entry.Quick) {
                    val hit = row.invocation
                    val rule = hit.rule
                    KeyboardRow(selected, Modifier.combinedClickable(
                        onClick = { ui.select(row) }, onLongClick = { ui.editCommand(rule) },
                    ), rowHeight) {
                        Label(rule.prefix, 49, Modifier.widthIn(min = 140.u, max = 315.u).padding(end = 25.u),
                            color = Accent, mono = true, medium = true)
                        Column(Modifier.weight(1f)) {
                            Label(rule.title, 50, medium = selected)
                            Label(ui.commands.description(rule), 38, color = Soft)
                        }
                        val hint = if (!hit.ready) "+ ${rule.hint}" else "↵"
                        Label(hint, 38, Modifier.padding(start = 16.u), color = if (selected) Accent else Ink)
                    }
                    return@itemsIndexed
                }
                val binding = if (row is Entry.App) ui.bindings.filterValues { it == row.app.id }.keys else emptySet()
                val note = when (row) {
                    is Entry.App -> if (binding.isEmpty()) "Приложение" else "Hold · ${binding.joinToString()}"
                    is Entry.Action, is Entry.Quick -> "Команда"
                    is Entry.Shortcut -> row.parent.label
                }
                KeyboardRow(selected, Modifier.combinedClickable(
                    onClick = { ui.select(row) },
                    onLongClick = { if (row is Entry.App) ui.actionsFor(row.app) else ui.addCommand(row) },
                ), rowHeight) {
                    Label(row.title, 53, Modifier.weight(1f), medium = selected, spacing = -0.8f)
                    Label(note, 37, Modifier.widthIn(max = 346.u).padding(start = 20.u), color = Soft)
                }
            }
        }
        Tools {
            when {
                ui.assigning != null -> Hint("Esc", "Отмена", ui::home)
                active != null -> Hint("Alt", "Изменить", ui::actions)
                rows.getOrNull(ui.cursor) is Entry.App -> Hint("Alt", "Действия", ui::actions)
                rows.isNotEmpty() -> Hint("Alt", "Создать команду", ui::actions)
                else -> Hint("Tab", "Фильтр") { ui.tab(1) }
            }
            val verb = when {
                ui.assigning != null -> "Назначить"
                active == null -> "Открыть"
                !active.invocation.ready -> "Ввести ${active.invocation.rule.hint}"
                else -> "Выполнить"
            }
            if (rows.isNotEmpty()) Hint("↵", verb, ui::enter)
        }
    }
}

@Composable
private fun QueryField(ui: Launcher, modifier: Modifier) {
    if (!ui.editingQuery) {
        Row(modifier.clickable { ui.editingQuery = true }.horizontalScroll(rememberScrollState(), reverseScrolling = true),
            verticalAlignment = Alignment.CenterVertically) {
            Label(ui.query.ifEmpty { "Поиск" }, 88, color = if (ui.query.isEmpty()) Soft else White, spacing = -2f)
            Spacer(Modifier.width(9.u))
            Spacer(Modifier.width(6.u).height(103.u).background(Accent))
        }
        return
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    var value by remember { mutableStateOf(TextFieldValue()) }
    val field = value.takeIf { it.text == ui.query } ?: TextFieldValue(ui.query, TextRange(ui.query.length))
    BasicTextField(field, { next ->
        value = next
        if (next.text != ui.query) ui.changeQuery(next.text)
    }, modifier.focusRequester(focus).semantics { contentDescription = "Запрос" },
        textStyle = TextStyle(color = White, fontSize = 72.t), cursorBrush = SolidColor(Accent), singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { ui.enter() }),
    )
}

@Composable
internal fun ActionScreen(ui: Launcher) {
    val app = ui.selectedApp ?: return
    Column(Modifier.fillMaxSize()) {
        Heading(app.label, onClick = ui::back)
        Rule()
        val list = rememberLazyListState()
        FollowSelection(list, ui.actionIndex)
        LazyColumn(Modifier.weight(1f), list) {
            itemsIndexed(AppAction.entries) { i, action ->
                KeyboardRow(i == ui.actionIndex, Modifier.clickable { ui.runAction(action) }) {
                    Label(action.letter.toString(), 42, Modifier.width(100.u), color = Soft, mono = true)
                    Label(action.title, 51, medium = i == ui.actionIndex)
                }
            }
        }
        Tools { Hint("Esc", "Назад", ui::back); Hint("↵", "Выбрать", ui::enter) }
    }
}

@Composable
internal fun KeyScreen(ui: Launcher, picking: Boolean) {
    Column(Modifier.fillMaxSize()) {
        Heading(if (picking) ui.selectedApp?.label.orEmpty() else "Клавиши", "A–Z", ui::back)
        Label(if (picking) "Нажми букву для назначения" else "Нажми букву, чтобы изменить запуск", 41,
            Modifier.padding(horizontal = 56.u, vertical = 18.u), color = Soft)
        Rule()
        val list = rememberLazyListState()
        FollowSelection(list, ui.keyIndex)
        LazyColumn(Modifier.weight(1f), list) {
            items(26) { i ->
                val key = 'A' + i
                val bound = ui.bound(key)?.label
                KeyboardRow(ui.keyIndex == i, Modifier.clickable { ui.chooseKey(key) }, 126.u) {
                    Label(key.toString(), 52, Modifier.width(125.u), mono = true)
                    Label(bound ?: if (key in ui.bindings) "Недоступно" else "Свободно", 47,
                        color = if (bound == null) Soft else White)
                }
            }
        }
        Tools {
            Hint("Esc", "Назад", ui::back)
            if (!picking && ui.selectedLetter in ui.bindings) Hint("Del", "Снять", ui::delete)
            else Hint("↵", "Выбрать", ui::enter)
        }
    }
}
