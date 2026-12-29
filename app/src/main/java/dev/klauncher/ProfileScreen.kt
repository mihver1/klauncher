package dev.klauncher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import java.time.DayOfWeek

@Composable
internal fun ProfileScreen(ui: Launcher) {
    val profiles = ui.profiles
    val menu = profiles.menu
    val pane = menu.pane
    val root = pane == ProfilePane.LIST
    val title = when (pane) {
        ProfilePane.LIST -> "Профили"
        ProfilePane.OPTIONS -> menu.owner.title
        ProfilePane.TIME -> "Расписание"
        ProfilePane.HUB -> "Фильтр Hub"
        ProfilePane.WIFI -> "Wi-Fi"
        ProfilePane.AUDIO -> "Bluetooth"
    }
    val note = when (pane) {
        ProfilePane.LIST -> if (profiles.automatic) "Автовыбор" else "Вручную"
        ProfilePane.OPTIONS -> "Профиль"
        else -> menu.owner.title
    }
    Column(Modifier.fillMaxSize()) {
        Heading(title, note, ui::back)
        Rule()
        key(pane, menu.editing) {
            if (menu.editing) ScheduleField(menu) else {
                val hint = when (pane) {
                    ProfilePane.WIFI -> "Только название подключённой сети. Без сканирования и координат. Сохраняется локальный отпечаток."
                    ProfilePane.AUDIO -> "Только подключённые гарнитуры и аудиосистемы. Без поиска устройств. Сохраняется локальный отпечаток."
                    ProfilePane.OPTIONS -> if (BuildConfig.WEATHER_ENABLED) "Приоритет: Bluetooth → Wi-Fi → время → Дом"
                        else "Приоритет: Bluetooth → время → Дом"
                    ProfilePane.HUB -> "Начальный вид. Приватность и история общие для всех профилей."
                    else -> ""
                }
                if (hint.isNotEmpty()) {
                    Label(hint, 38, Modifier.padding(horizontal = 56.u, vertical = 20.u), Ink, lines = 4)
                    Rule()
                }
                if (pane == ProfilePane.TIME) Days(menu)
                val list = rememberLazyListState()
                val rows = menu.options()
                FollowSelection(list, menu.cursor)
                ResultList(list, if (root || pane == ProfilePane.HUB) 5 else 4) { height ->
                    itemsIndexed(rows) { i, item ->
                        val selected = i == menu.cursor
                        val profile = if (root) LauncherProfile.entries.getOrNull(i) else null
                        KeyboardRow(selected, Modifier.clickable { menu.choose(pane, i, item) }, minOf(height, 166.u)) {
                            if (root) Label(if (profile == null) "A" else "${i + 1}", 43, Modifier.width(82.u), Accent, mono = true)
                            Column(Modifier.weight(1f)) {
                                Label(item.label, 49, medium = selected, lines = if (root) 1 else 2)
                                if (item.detail.isNotEmpty()) Label(item.detail, 37, color = Soft, lines = if (root) 1 else 2)
                            }
                            if (item.checked == true) Label("✓", 49, color = Accent)
                            if (profile != null) {
                                val description = "Настроить · ${profile.title}"
                                Label("Настроить ›", 39, Modifier.clickable { menu.configure(profile) }
                                    .semantics { contentDescription = description }.padding(start = 28.u, top = 32.u, bottom = 32.u), Ink)
                            } else if (item.note.isNotEmpty()) Label(item.note, 40, Modifier.padding(start = 20.u), Accent)
                        }
                    }
                }
            }
        }
        if (menu.error.isNotEmpty()) Label(menu.error, 39, Modifier.padding(horizontal = 56.u, vertical = 12.u), Accent, lines = 2)
        key("profile-tools", pane, menu.editing) {
            Tools {
                Hint("Esc", "Назад", ui::back)
                when {
                    menu.editing -> Unit
                    menu.pane == ProfilePane.LIST -> Hint("R", "Настроить") { menu.key('R') }
                    menu.pane == ProfilePane.TIME -> Hint("S", "Сохранить") { menu.key('S') }
                    else -> Hint("J/K", "Список") { menu.move(1) }
                }
                Hint("↵", if (menu.editing) "Готово" else "Выбрать", menu::enter)
            }
        }
    }
}

@Composable
private fun Days(menu: ProfileMenu) {
    Column(Modifier.padding(horizontal = 56.u, vertical = 18.u)) {
        Label("Дни начала · клавиши 1–7", 38, color = Ink)
        Row(Modifier.fillMaxWidth().padding(top = 14.u), horizontalArrangement = Arrangement.spacedBy(14.u)) {
            listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс").forEachIndexed { index, label ->
                val picked = DayOfWeek.of(index + 1) in menu.days
                Box(Modifier.weight(1f).background(if (picked) Accent else Line, RoundedCornerShape(12.u))
                    .clickable { menu.number(index + 1) }.padding(vertical = 21.u), contentAlignment = Alignment.Center) {
                    Label(label, 40, color = if (picked) Background else White, medium = true)
                }
            }
        }
    }
    Rule()
}

@Composable
private fun ColumnScope.ScheduleField(menu: ProfileMenu) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(56.u)) {
        Label("Начало и конец", 42, color = Ink)
        BasicTextField(menu.draft.orEmpty(), menu::change, Modifier.fillMaxWidth().padding(vertical = 32.u)
            .focusRequester(focus).launcherEditor().semantics { contentDescription = "Время профиля" },
            textStyle = TextStyle(color = White, fontSize = 62.t), singleLine = true,
            cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { menu.enter() }),
        )
        Rule()
        Label("09:00-18:00 или 0900 1800. Для ночи — 22:00-06:00. Одинаковые часы — весь день.",
            42, Modifier.padding(top = 30.u), Soft, lines = 5)
    }
}
