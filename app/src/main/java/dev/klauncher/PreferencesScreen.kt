package dev.klauncher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import java.time.Instant

@Composable
internal fun PreferencesScreen(ui: Launcher) {
    val prefs = ui.prefs
    val draft = ui.commands.draft
    if (draft != null) {
        if (ui.commands.picking) TargetPicker(ui) else CommandEditor(ui, draft)
        return
    }
    val mode = prefs.section
    val editing = prefs.editing
    val note = when (mode) {
        Section.ROOT -> "KLauncher"
        Section.UPDATES -> BuildConfig.VERSION_NAME
        Section.COMMANDS -> "? · список"
        Section.SOURCES -> "Все"
        Section.ACCENT -> "${prefs.tint.ordinal + 1} / ${Tint.entries.size}"
        Section.CALENDARS -> if (prefs.selected == null) "" else "Выбрано: ${prefs.selected?.size}"
        Section.CITY -> if (editing) "" else "Найдено: ${ui.weather.matches.size}"
        else -> ""
    }
    Column(Modifier.fillMaxSize()) {
        Heading(mode.title, note, ui::back)
        Rule()
        key(mode, editing) {
            when {
                mode == Section.ACCENT -> Palette(ui)
                editing -> CitySearch(ui)
                else -> SettingsList(ui)
            }
        }
        Tools {
            Hint("Esc", "Назад", ui::back)
            if (mode == Section.ACCENT) Hint("J/K", "Цвет") { prefs.move(1) }
            if (mode == Section.COMMANDS) Hint("N", "Новая") { ui.commands.edit() }
            val action = when {
                editing -> "Найти"
                mode == Section.COMMANDS -> if (prefs.cursor == 0) "Создать" else "Изменить"
                mode == Section.ACCENT -> "Готово"
                mode == Section.ROOT -> "Открыть"
                else -> "Выбрать"
            }
            Hint("↵", action, ui::enter)
        }
    }
}

@Composable
private fun ColumnScope.SettingsList(ui: Launcher) {
    val prefs = ui.prefs
    val list = rememberLazyListState()
    val menu = prefs.options()
    val summary = prefs.section == Section.CALDAV || prefs.section == Section.WEATHER || prefs.section == Section.UPDATES
    val first = if (summary && prefs.cursor > 0) prefs.cursor + 1 else prefs.cursor
    FollowSelection(list, first)
    if (prefs.section == Section.UPDATES) {
        val state = ui.updates
        UpdateNotes(state)
        // A check can change both the first action and the number of rows under the keyboard cursor.
        LaunchedEffect(state.busy, state.problem, state.release, state.downloaded) {
            prefs.focusUpdateStatus()
            list.scrollToItem(0)
        }
    }
    LazyColumn(Modifier.weight(1f), list) {
        if (summary) item {
            if (prefs.section == Section.CALDAV) {
                Note("В DAVx⁵ добавь аккаунт по URL сервера, логину и паролю приложения. На вкладке CalDAV отметь нужные календари и запусти синхронизацию. Затем вернись в «Календари» и выбери их в списке Android.")
                Rule()
            } else if (prefs.section == Section.UPDATES) UpdateSummary(ui.updates)
            else WeatherSummary(ui)
        }
        itemsIndexed(menu) { index, item ->
            val active = index == prefs.cursor
            val checked = item.checked
            val semantics = if (checked == null) Modifier else Modifier.semantics {
                stateDescription = if (checked) "Включено" else "Выключено"
            }
            KeyboardRow(active, semantics.clickable { prefs.activate(index, item) }, height = 150.u) {
                Column(Modifier.weight(1f)) {
                    Label(item.label, 50, medium = active, spacing = -.7f)
                    if (item.detail.isNotBlank()) {
                        Spacer(Modifier.height(5.u))
                        Label(item.detail, 38, color = Soft)
                    }
                }
                if (item.swatch != null) {
                    Spacer(Modifier.size(36.u).background(item.swatch, CircleShape))
                }
                if (item.note.isNotEmpty()) {
                    Label(item.note, 41, Modifier.widthIn(max = 445.u).padding(start = 18.u), color = if (active) Accent else Soft)
                }
                if (checked != null) {
                    val color = if (checked) Accent else Soft
                    Box(Modifier.size(58.u).border(3.u, color, CircleShape), contentAlignment = Alignment.Center) {
                        if (checked) Spacer(Modifier.size(33.u).background(color, CircleShape))
                    }
                }
            }
        }
        if (prefs.section == Section.CALENDARS && ui.agenda.allowed && prefs.sources?.isEmpty() == true) {
            item { Note("В Android нет видимых календарей. Проверь синхронизацию и включи отображение календаря в приложении «Календарь».") }
        }
        if (prefs.section == Section.WEATHER || prefs.section == Section.CITY) item { Attribution(ui) }
    }
}

@Composable
private fun Note(text: String) {
    Label(text, 42, Modifier.padding(horizontal = 56.u, vertical = 36.u), color = Ink, lines = Int.MAX_VALUE)
}

@Composable
private fun ColumnScope.Palette(ui: Launcher) {
    val selected = ui.prefs.tint
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 56.u)) {
        Spacer(Modifier.height(48.u))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ClockText(clockFormat.format(ui.now), Modifier.weight(1f))
            Label(selected.title, 62, color = Accent, medium = true)
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.u, bottom = 52.u),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Label("СЕГОДНЯ", 34, color = Accent, mono = true, spacing = 2f)
            Label("#%06X".format(selected.color.toArgb() and 0xffffff), 38, color = Soft, mono = true)
        }
        Rule()
        Spacer(Modifier.height(62.u))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Tint.entries.forEach { tint ->
                val isOn = tint == selected
                val ring = if (isOn) Modifier.border(5.u, tint.color, CircleShape) else Modifier
                Box(Modifier.size(112.u).selectable(isOn, role = Role.RadioButton) { ui.prefs.chooseTint(tint) }
                    .semantics { contentDescription = tint.title }.then(ring), contentAlignment = Alignment.Center) {
                    Spacer(Modifier.size(83.u).background(tint.color, CircleShape))
                    if (isOn) Label("✓", 51, color = Background, medium = true)
                }
            }
        }
        Spacer(Modifier.height(52.u))
        Label("Коснись цвета или листай клавишами J и K. Сохраняется сразу.", 42, color = Soft, lines = 3)
    }
}

@Composable
private fun ColumnScope.CitySearch(ui: Launcher) {
    val weather = ui.weather
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
        BasicTextField(
            value = weather.query, onValueChange = weather::edit,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 46.u)
                .focusRequester(focus).launcherEditor(),
            textStyle = TextStyle(color = White, fontSize = 66.t), cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { weather.search() }), singleLine = true,
            decorationBox = { input -> Box {
                if (weather.query.isEmpty()) Label("Название города", 66, color = Soft)
                input()
            } },
        )
        Rule()
        if (weather.searching || weather.feedback.isNotEmpty()) {
            Label(if (weather.searching) "Ищу…" else weather.feedback, 43,
                Modifier.padding(start = 56.u, end = 56.u, top = 34.u), color = Accent, lines = 3)
        }
        Note("Нажми «Найти», чтобы отправить название в Open-Meteo. После выбора города лаунчер раз в 30 минут запрашивает погоду по координатам города. Геолокация телефона не нужна.")
        Attribution(ui)
    }
}

@Composable
private fun WeatherSummary(ui: Launcher) {
    val weather = ui.weather
    val place = weather.city ?: return
    val now = ui.now
    val data = weather.display
    Column(Modifier.padding(horizontal = 56.u, vertical = 27.u)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label(place.name, 61, Modifier.weight(1f), medium = true)
            if (data != null) {
                WeatherGlyph(data, Modifier.size(70.u))
                Label("  ${data.degrees}C", 66)
            }
        }
        val status = when {
            weather.refreshing -> "Обновляю…"
            weather.unavailable -> "Не удалось обновить"
            data == null -> "Нет свежих данных"
            else -> description(data.code)
        }
        val time = data?.let {
            val at = Instant.ofEpochMilli(it.fetchedAt).atZone(now.zone)
            val day = if (at.toLocalDate() == now.toLocalDate()) "" else "вчера "
            " · $day${clockFormat.format(at)}"
        }.orEmpty()
        Label(status + time, 41, Modifier.padding(top = 7.u), color = Soft, lines = 2)
    }
    Rule()
}

@Composable
private fun Attribution(ui: Launcher) {
    Label("Погода: Open-Meteo.com · Города: GeoNames", 36,
        Modifier.fillMaxWidth().clickable(onClick = ui::weatherSource).padding(horizontal = 56.u, vertical = 36.u),
        color = Soft, lines = 2)
}
