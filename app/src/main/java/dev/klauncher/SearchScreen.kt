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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

@Composable
internal fun SearchScreen(ui: Launcher) {
    val rows = ui.results
    val list = rememberLazyListState()
    FollowSelection(list, ui.cursor, ui.query to ui.searchTab)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 56.u).heightIn(min = 152.u),
            verticalAlignment = Alignment.CenterVertically) {
            val scroll = rememberScrollState()
            Row(Modifier.weight(1f).horizontalScroll(scroll, reverseScrolling = true),
                verticalAlignment = Alignment.CenterVertically) {
                Label(ui.query.ifEmpty { "Поиск" }, 88, color = if (ui.query.isEmpty()) Soft else White, spacing = -2f)
                Spacer(Modifier.width(9.u))
                Spacer(Modifier.width(6.u).height(103.u).background(Accent))
            }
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
                val binding = if (row is Entry.App) ui.bindings.filterValues { it == row.app.id }.keys else emptySet()
                val note = when (row) {
                    is Entry.App -> if (binding.isEmpty()) "Приложение" else "Hold · ${binding.joinToString()}"
                    is Entry.Action -> "Команда"
                    is Entry.Shortcut -> row.parent.label
                }
                KeyboardRow(selected, Modifier.combinedClickable(
                    onClick = { ui.select(row) },
                    onLongClick = { if (row is Entry.App) ui.actionsFor(row.app) },
                ), rowHeight) {
                    Label(row.title, 53, Modifier.weight(1f), medium = selected, spacing = -0.8f)
                    Label(note, 37, Modifier.widthIn(max = 346.u).padding(start = 20.u), color = Soft)
                }
            }
        }
        Tools {
            when {
                ui.assigning != null -> Hint("Esc", "Отмена", ui::home)
                rows.getOrNull(ui.cursor) is Entry.App -> Hint("Alt", "Действия", ui::actions)
                else -> Hint("Tab", "Фильтр") { ui.tab(1) }
            }
            if (rows.isNotEmpty()) Hint("↵", if (ui.assigning == null) "Открыть" else "Назначить", ui::enter)
        }
    }
}

@Composable
internal fun ActionScreen(ui: Launcher) {
    val app = ui.selectedApp ?: return
    val actions = listOf("B" to "Назначить клавишу", "I" to "О приложении",
        "D" to "Снять назначения", "O" to "Открыть")
    Column(Modifier.fillMaxSize()) {
        Heading(app.label, onClick = ui::back)
        Rule()
        val list = rememberLazyListState()
        FollowSelection(list, ui.actionIndex)
        LazyColumn(Modifier.weight(1f), list) {
            itemsIndexed(actions) { i, (key, label) ->
                KeyboardRow(i == ui.actionIndex, Modifier.clickable { ui.runAction(i) }) {
                    Label(key, 42, Modifier.width(100.u), color = Soft, mono = true)
                    Label(label, 51, medium = i == ui.actionIndex)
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
