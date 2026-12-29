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
import dev.klauncher.tasks.QueueId

@Composable
internal fun TaskScreen(ui: Launcher) {
    val panel = ui.tasks
    val page = panel.pane
    val tab = panel.tab
    val listing = page == TaskPane.LIST
    val queue = panel.queue
    val title = when {
        !listing -> page.title
        queue != null -> queue.name
        panel.focused -> "В фокусе"
        else -> page.title
    }
    val note = when {
        panel.editing -> "Esc · Отмена"
        !listing -> "‹ Назад"
        queue != null -> "‹ Очереди"
        panel.focused -> ""
        else -> "Tab · ${panel.rows.size}"
    }
    Column(Modifier.fillMaxSize()) {
        Heading(title, note, panel::back)
        if (listing) {
            Tabs(TaskTab.entries.map { it.label }, tab.ordinal) { panel.tab(it - tab.ordinal) }
        } else Rule()
        val tip = when {
            panel.problem.isNotEmpty() -> panel.problem
            page == TaskPane.REPLACE -> "Текущий сеанс завершится. Статус прежней задачи не изменится."
            page == TaskPane.DELETE -> "Задачу и её описание нельзя будет восстановить."
            page == TaskPane.DELETE_QUEUE -> "Удалить пустую очередь?"
            listing && tab == TaskTab.FOCUS && !panel.focused -> "Выбери задачу · она попадёт в план на сегодня"
            listing && tab == TaskTab.TODAY && panel.rows.isNotEmpty() -> "Порядок на сегодня · T убрать · F фокус · D готово"
            listing && tab == TaskTab.ALL && panel.rows.isNotEmpty() -> "T на сегодня · F фокус · D готово · ↵ карточка"
            else -> ""
        }
        if (tip.isNotEmpty()) {
            Label(tip, 38, Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 19.u)
                .semantics { liveRegion = LiveRegionMode.Polite }, if (panel.problem.isEmpty()) Ink else Accent, lines = 3)
            Rule()
        }
        key(page, tab, queue?.id, panel.focused) {
            if (panel.editing) TaskField(panel) else {
                val list = rememberLazyListState()
                val rows = panel.rows
                FollowSelection(list, panel.cursor, panel.filterLabel)
                ResultList(list, slots = if (panel.focused && listing) 4 else 5) { height ->
                    if (rows.isEmpty()) item {
                        when (tab) {
                            TaskTab.TODAY -> EmptyPanel("План пока пуст", "N — новая задача на сегодня. В списке «Все» нажми T, чтобы добавить существующую.")
                            TaskTab.DONE -> EmptyPanel("Нет выполненных задач", "Нажми D в списке, чтобы завершить задачу.")
                            TaskTab.QUEUES -> EmptyPanel("В очереди пока пусто", "N — добавить задачу. Для переноса из другой очереди открой карточку и нажми Q.")
                            else -> EmptyPanel("Здесь пока пусто", "Нажми N или набери в поиске: todo Купить молоко")
                        }
                    }
                    itemsIndexed(rows) { index, row ->
                        val selected = index == panel.cursor
                        KeyboardRow(selected, Modifier.clickable { panel.pick(page, index, row) }, height) {
                            if (row.note.isNotEmpty()) Label(row.note, 42, Modifier.width(96.u), Accent, mono = true)
                            Column(Modifier.weight(1f)) {
                                Label(row.label, 49, medium = selected, lines = if (page == TaskPane.CARD) 3 else 2)
                                if (row.detail.isNotEmpty()) Label(row.detail, 37, Modifier.padding(top = 5.u), Soft,
                                    lines = if (listing) 1 else 2)
                            }
                        }
                    }
                }
            }
        }
        TaskActions(panel)
    }
}

@Composable
private fun TaskActions(panel: TaskPanel) {
    Tools {
        when {
            panel.editing -> {
                Hint("Esc", "Отмена", panel::back)
                Hint(if (panel.multiline) "Shift ↵" else "↵", "Сохранить", panel::enter)
            }
            panel.pane == TaskPane.CARD -> {
                Hint("Esc", "Назад", panel::back)
                Hint("J/K", "Выбор") { panel.move(1) }
                Hint("↵", "Открыть", panel::enter)
            }
            panel.pane != TaskPane.LIST -> {
                Hint("Esc", "Отмена", panel::back)
                Hint("↵", "Выбрать", panel::enter)
            }
            panel.tab == TaskTab.ALL -> {
                Hint("N", "Новая") { panel.key('N') }
                Hint("W", panel.filterLabel) { panel.key('W') }
            }
            panel.tab == TaskTab.TODAY -> {
                Hint("N", "Новая") { panel.key('N') }
                Hint("U", "Выше") { panel.key('U') }
                Hint("I", "Ниже") { panel.key('I') }
            }
            panel.tab == TaskTab.QUEUES -> {
                Hint("N", if (panel.directory) "Очередь" else "Задача") { panel.key('N') }
                if (panel.queue?.id != null && panel.queue?.id != QueueId.INBOX) {
                    Hint("R", "Имя") { panel.key('R') }
                    Hint("X", "Удалить") { panel.key('X') }
                } else Hint("↵", "Открыть", panel::enter)
            }
            panel.tab == TaskTab.DONE -> {
                Hint("D", "Вернуть") { panel.key('D') }
                Hint("↵", "Открыть", panel::enter)
            }
            panel.focused -> {
                Hint("Esc", "Назад", panel::back)
                Hint("↵", "Выбрать", panel::enter)
            }
            else -> {
                Hint("N", "Новая") { panel.key('N') }
                Hint("↵", "В фокус", panel::enter)
            }
        }
    }
}

@Composable
private fun ColumnScope.TaskField(panel: TaskPanel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val page = panel.pane
    val hint = when (page) {
        TaskPane.CREATE -> when {
            panel.tab == TaskTab.TODAY -> "Название · Inbox · на сегодня"
            else -> "Название · ${panel.queue?.name ?: "Inbox"}"
        }
        TaskPane.BODY -> "До 4096 знаков · Enter для новой строки"
        TaskPane.TITLE -> "Одна строка · до 512 знаков"
        else -> "До 60 знаков · уникальное имя"
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(56.u)) {
        Label(hint, 40, color = Soft, lines = 2)
        BasicTextField(panel.text, { if (panel.pane == page) panel.change(it) },
            Modifier.fillMaxWidth().padding(vertical = 26.u).focusRequester(focus).launcherEditor()
                .semantics { contentDescription = page.title },
            textStyle = TextStyle(color = White, fontSize = 52.t), singleLine = !panel.multiline,
            minLines = if (panel.multiline) 3 else 1, maxLines = if (panel.multiline) 7 else 1,
            cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(imeAction = if (panel.multiline) ImeAction.Default else ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (panel.pane == page) panel.enter() }),
        )
        Rule()
    }
}
