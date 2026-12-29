package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

@Composable
internal fun BackupScreen(ui: Launcher) {
    val panel = ui.backup
    val review = panel.preview
    val current = panel.current
    val rows = remember(review) { review?.details().orEmpty() }
    Column(Modifier.fillMaxSize()) {
        if (review == null) Heading("Резервная копия", "JSON", panel::back)
        else Heading("Импорт", "Проверка", panel::back)
        Rule()
        if (panel.feedback.isNotEmpty()) {
            Label(panel.feedback, 41, Modifier.padding(horizontal = 56.u, vertical = 22.u)
                .semantics { liveRegion = LiveRegionMode.Polite }, color = Accent, lines = 3)
        }
        key(review) {
            val list = rememberLazyListState()
            FollowSelection(list, if (panel.cursor == 0) 0 else panel.cursor + 1)
            LazyColumn(Modifier.weight(1f), list) {
                item { BackupSummary(current, review, ui.profiles.active.title) }
                if (review == null) {
                    item { BackupAction(panel, null, 0, "Экспорт", "Сохранить файл JSON", "E") }
                    item { BackupAction(panel, null, 1, "Импорт", "Сначала проверить файл · до 256 КБ", "I") }
                    item {
                        Label("Не входят макросы и их клавиши, переключатели и правила профилей, контакты, рабочий профиль Android, задачи, заметки, буфер, сигналы, Hub, библиотека, блоки, календари и погода.",
                            38, Modifier.padding(horizontal = 56.u, vertical = 24.u), Soft, lines = Int.MAX_VALUE)
                    }
                } else {
                    item { BackupAction(panel, review, 0, "Отмена", "Оставить текущие настройки", "Esc") }
                    itemsIndexed(rows) { index, (title, destination) ->
                        KeyboardRow(panel.cursor == index + 1, Modifier) {
                            Column {
                                Label(title, 44, medium = true, lines = Int.MAX_VALUE)
                                Label(destination, 38, color = Ink, lines = Int.MAX_VALUE)
                            }
                        }
                    }
                    item { BackupAction(panel, review, rows.size + 1, "Заменить настройки", "Применить эту копию", "↵") }
                }
            }
        }
        Tools {
            if (panel.canBack) Hint("Esc", if (panel.busy) "Отмена" else "Назад", panel::back)
            if (!panel.busy) {
                if (review != null && panel.cursor == 0) Hint("K", "В конец") { panel.move(-1) }
                else Hint("J/K", "Список") { panel.move(1) }
                val action = when {
                    review == null || panel.cursor == 0 -> "Выбрать"
                    panel.cursor == panel.lastIndex -> "Заменить"
                    else -> "Далее"
                }
                Hint("↵", action, panel::enter)
            }
        }
    }
}

@Composable
private fun BackupSummary(current: LauncherBackup, review: LauncherBackup?, profile: String) {
    fun change(before: Any, after: Any?) = if (after == null) "$before" else "$before → $after"
    val keys = change(current.keyCount, review?.keyCount)
    val commands = change(current.rules.size, review?.rules?.size)
    val tint = change(current.tint.title, review?.tint?.title)
    Column(Modifier.padding(horizontal = 56.u, vertical = 24.u)) {
        Label("Клавиши: $profile · команды и цвет общие", 39, color = Accent, lines = 2)
        Label("Назначения: $keys  ·  Команды: $commands\nЦвет акцента: $tint", 43, lines = Int.MAX_VALUE)
        Spacer(Modifier.height(18.u))
        val note = if (review == null) {
            "JSON не зашифрован. Назначения, названия и ссылки видны всем, у кого есть файл."
        } else {
            "Копия заменит переносимые настройки и совпадающие клавиши. В других профилях привязки к изменённым командам снимутся. Проверь сайты: они могут получать текст запросов."
        }
        Label(note, 39, color = Ink, lines = Int.MAX_VALUE)
    }
    Rule()
}

@Composable
private fun BackupAction(
    panel: BackupPanel, review: LauncherBackup?, index: Int, title: String, detail: String, key: String,
) {
    val active = index == panel.cursor
    KeyboardRow(active, Modifier.clickable(enabled = !panel.busy) { panel.activate(index, review) }) {
        Column(Modifier.weight(1f)) {
            Label(title, 50, medium = active, lines = 2)
            Label(detail, 38, color = Soft, lines = 2)
        }
        Label(key, 42, color = if (active) Accent else Soft, mono = true)
    }
}

// Show the actual destinations, not only the potentially misleading names in the file.
private fun LauncherBackup.details() = buildList {
    for ((letter, id) in bindings.toSortedMap()) add("Удержание $letter" to id)
    for ((key, encoded) in holds.toSortedMap()) {
        val action = HoldAction.parse(encoded)
        val target = if (action.kind == HoldKind.SETTINGS) Command.valueOf(action.value).title else action.value
        add("Удержание $key" to listOf(action.kind.title, target).filter { it.isNotEmpty() }.joinToString(" · "))
    }
    for (rule in rules) {
        val destination = when (rule.target) {
            QuickRule.WEB -> rule.url
            QuickRule.SHARE -> "Поделиться текстом через Android"
            QuickRule.DIAL -> "Открыть номеронабиратель"
            else -> Command.entries.find { "command:${it.name}" == rule.target }?.title ?: rule.target
        }
        add("${rule.prefix} · ${rule.title}" to destination)
    }
}
