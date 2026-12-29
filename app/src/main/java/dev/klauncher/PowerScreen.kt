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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction

@Composable
internal fun PowerScreen(ui: Launcher) {
    val panel = ui.power
    val kind = panel.section
    Column(Modifier.fillMaxSize()) {
        Heading(kind?.title ?: "Действие", ui.slot.title, ui::back)
        Rule()
        if (kind == HoldKind.PROFILE) {
            Label("Общая клавиша. Назначения под ней сохранятся.", 37,
                Modifier.padding(horizontal = 56.u, vertical = 15.u), Ink, lines = 2)
        }
        if (panel.editing) {
            val site = kind == HoldKind.SITE
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(56.u)) {
                val label = if (site) "Адрес сайта" else "Длительность и подпись"
                Label(label, 42, color = Ink)
                BasicTextField(panel.draft, panel::change, Modifier.fillMaxWidth().padding(vertical = 35.u)
                    .focusRequester(focus).launcherEditor().semantics { contentDescription = label },
                    textStyle = TextStyle(color = White, fontSize = 60.t), singleLine = true,
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { panel.enter() }),
                    decorationBox = { input -> Box {
                        if (panel.draft.isEmpty()) Label(if (site) "example.org" else "25м Фокус", 60, color = Soft)
                        input()
                    } },
                )
                Rule()
                val tip = if (site) "Только HTTPS. Сайт откроется в браузере."
                    else "Например: 45с, 5м Чай или 1h30m. Удержание запускает таймер."
                Label(panel.problem.ifEmpty { tip }, 42, Modifier.padding(top = 30.u),
                    if (panel.problem.isEmpty()) Soft else Accent, lines = 4)
            }
        } else key(kind) {
            val list = rememberLazyListState()
            FollowSelection(list, panel.cursor)
            ResultList(list, slots = if (kind == HoldKind.PROFILE) profileTargets.size else 5) { height ->
                if (kind == null) itemsIndexed(HoldKind.entries) { i, item ->
                    KeyboardRow(i == panel.cursor, Modifier.clickable { panel.choose(item) }, height) {
                        Label(item.letter.toString(), 47, Modifier.width(92.u), color = Accent, mono = true)
                        Column(Modifier.weight(1f)) {
                            Label(item.title, 50, medium = i == panel.cursor)
                            Label(item.hint, 38, color = Soft)
                        }
                    }
                } else if (panel.choices.isEmpty()) item {
                    if (kind == HoldKind.SHORTCUT) EmptyPanel("Нет ярлыков",
                        "Выбери KLauncher домашним экраном. Ярлыки должны быть доступны у приложений личного профиля.")
                    else EmptyPanel("Нет команд", "Создай команду в настройках KLauncher.")
                } else itemsIndexed(panel.choices) { i, choice ->
                    KeyboardRow(i == panel.cursor, Modifier.clickable { panel.pick(choice) }, height) {
                        if (kind == HoldKind.PROFILE) {
                            Label(choice.title, 48, Modifier.weight(1f), medium = i == panel.cursor)
                            val current = ui.holds[ui.slot] == choice.target
                            Label(if (current) "✓" else choice.hint, 38, color = if (current) Accent else Soft)
                        } else Column {
                            Label(choice.title, 50, medium = i == panel.cursor)
                            Label(choice.hint, 38, color = Soft)
                        }
                    }
                }
            }
        }
        Tools {
            Hint("Esc", "Назад", ui::back)
            if (kind == HoldKind.PROFILE && ui.holds[ui.slot]?.kind == HoldKind.PROFILE) {
                Hint("Del", "Снять", ui::delete)
            } else if (!panel.editing) Hint("J/K", "Список") { panel.move(1) }
            Hint("↵", if (panel.editing) "Назначить" else "Выбрать", panel::enter)
        }
    }
}
