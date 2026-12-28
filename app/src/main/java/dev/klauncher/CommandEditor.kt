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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

@Composable
internal fun CommandEditor(ui: Launcher, draft: QuickRule) {
    val panel = ui.commands
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxSize()) {
        Heading(if (panel.existing) "Команда" else "Новая команда", onClick = ui::back)
        Rule()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 56.u)) {
            Row(Modifier.fillMaxWidth().clickable(onClick = panel::chooseTarget).heightIn(min = 125.u),
                verticalAlignment = Alignment.CenterVertically) {
                Label("Действие", 39, Modifier.width(242.u), color = Soft)
                Label(panel.targetLabel(draft), 47, Modifier.weight(1f), color = Accent)
                Label("›", 61, color = Accent)
            }
            Rule()
            CommandField("Префикс", draft.prefix, "Например, gh", Modifier.focusRequester(focus)) {
                panel.update(draft.copy(prefix = it))
            }
            CommandField("Название", draft.title, if (draft.target == QuickRule.WEB) "По умолчанию — сайт" else "Название") {
                panel.update(draft.copy(title = it))
            }
            if (draft.target == QuickRule.WEB) {
                CommandField("Ссылка", draft.url, "https://site.ru/?q={q}", link = true) {
                    panel.update(draft.copy(url = it))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Label("Вместо {q} подставится запрос. Без {q} откроется сама ссылка.", 36,
                        Modifier.weight(1f).padding(vertical = 19.u), color = Soft, lines = 3)
                    if (QuickRule.TOKEN !in draft.url) {
                        Label("+ {q}", 43, Modifier.clickable { panel.update(draft.copy(url = draft.url + QuickRule.TOKEN)) }
                            .padding(start = 25.u, top = 27.u, bottom = 27.u), color = Accent, mono = true)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 114.u), verticalAlignment = Alignment.CenterVertically) {
                val preview = draft.copy(prefix = draft.prefix.trim().ifBlank { "префикс" }).usage
                Label("$preview  ↵", 41, Modifier.weight(1f), color = Accent, mono = true)
                if (panel.existing) Label("Удалить", 39, Modifier.clickable(onClick = panel::askDelete)
                    .padding(start = 25.u, top = 29.u, bottom = 29.u), color = Ink)
            }
        }
        if (panel.error.isNotEmpty()) Label(panel.error, 39, Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 14.u),
            color = Accent, lines = 3)
        Tools {
            Hint("Esc", "Назад", ui::back)
            Hint("Alt", "Действие", panel::chooseTarget)
            Hint("⇧↵", "Сохранить", ui.prefs::saveCommand)
        }
    }
    if (panel.deleting) AlertDialog(
        onDismissRequest = panel::back, containerColor = Color(0xFF1B1D1D),
        title = { Label("Удалить команду?", 54, medium = true, lines = 2) },
        text = { Label("Пропадёт только команда в KLauncher.", 42, color = Ink, lines = 3) },
        confirmButton = { TextButton(onClick = ui.prefs::deleteCommand) { Label("Да, удалить", 43, color = Accent) } },
        dismissButton = { TextButton(onClick = panel::back) { Label("Отмена", 43) } },
    )
}

@Composable
private fun CommandField(label: String, value: String, hint: String, modifier: Modifier = Modifier,
                         link: Boolean = false, edit: (String) -> Unit) {
    val manager = LocalFocusManager.current
    Row(Modifier.fillMaxWidth().heightIn(min = 123.u), verticalAlignment = Alignment.CenterVertically) {
        Label(label, 39, Modifier.width(242.u), color = Soft)
        BasicTextField(
            value, { edit(it.filterNot(Char::isISOControl)) },
            modifier.weight(1f).launcherEditor().semantics { contentDescription = label }.padding(vertical = 22.u),
            textStyle = TextStyle(color = White, fontSize = if (link) 41.t else 48.t, lineHeight = 52.t),
            cursorBrush = SolidColor(Accent), singleLine = !link, maxLines = if (link) 3 else 1,
            keyboardOptions = KeyboardOptions(keyboardType = if (link) KeyboardType.Uri else KeyboardType.Text,
                imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { manager.moveFocus(FocusDirection.Next) }),
            decorationBox = { input -> Box { if (value.isEmpty()) Label(hint, 41, color = Soft); input() } },
        )
    }
    Rule()
}

@Composable
internal fun TargetPicker(ui: Launcher) {
    val panel = ui.commands
    val choices = panel.choices
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    FollowSelection(list, panel.selected, panel.filter)
    Column(Modifier.fillMaxSize()) {
        Heading("Действие", onClick = ui::back)
        Rule()
        BasicTextField(
            panel.filter, panel::search, Modifier.fillMaxWidth().focusRequester(focus).launcherEditor()
                .semantics { contentDescription = "Поиск действия" }.padding(horizontal = 56.u, vertical = 31.u),
            textStyle = TextStyle(color = White, fontSize = 53.t), singleLine = true, cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { panel.pick() }),
            decorationBox = { input -> Box {
                if (panel.filter.isEmpty()) Label("Приложение, ярлык или команда", 46, color = Soft)
                input()
            } },
        )
        Rule()
        ResultList(list, slots = 5) { height ->
            if (choices.isEmpty()) item { EmptyPanel("Нет действий", "Попробуй другое название.") }
            itemsIndexed(choices, key = { _, item -> item.id }) { i, item ->
                KeyboardRow(i == panel.selected, Modifier.clickable { panel.pick(item) }, height) {
                    Label(item.title, 48, Modifier.weight(1f), medium = i == panel.selected)
                    Label(item.type, 37, Modifier.widthIn(max = 315.u).padding(start = 12.u), color = Soft)
                }
            }
        }
        Tools {
            Hint("Esc", "Назад", ui::back)
            Hint("⇧J/K", "Выбор") { panel.move(1) }
            Hint("↵", "Готово") { panel.pick() }
        }
    }
}
