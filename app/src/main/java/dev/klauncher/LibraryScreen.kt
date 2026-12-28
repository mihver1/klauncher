package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import dev.klauncher.catalog.LaunchApp

@Composable
internal fun LibraryScreen(ui: Launcher) {
    val panel = ui.library
    val app = panel.target
    val field = panel.field
    Column(Modifier.fillMaxSize()) {
        when {
            panel.clearing -> {
                Heading("Очистить список?", onClick = ui::back)
                Rule()
                EmptyPanel("Недавние запуски",
                    "Удалится только история KLauncher на этом устройстве. Избранное и папки останутся.",
                    Modifier.weight(1f))
                Tools { Hint("Esc", "Отмена", ui::back); Hint("↵", "Очистить", panel::enter) }
            }
            panel.managing && app == null -> {
                Heading("Библиотека", onClick = ui::back)
                Rule()
                EmptyPanel("Приложение недоступно", "Проверь, включён ли профиль.", Modifier.weight(1f))
                Tools { Hint("Esc", "Назад", ui::back) }
            }
            app != null && field != null -> LibraryEditor(ui, app, field)
            app != null -> LibraryMenu(ui, app)
            else -> LibraryList(ui)
        }
    }
}

@Composable
private fun ColumnScope.LibraryList(ui: Launcher) {
    val panel = ui.library
    val list = rememberLazyListState()
    val query = if (panel.editing) panel.draft else panel.filter
    val index = panel.index
    FollowSelection(list, if (panel.size == 0) -1 else index, Triple(panel.tab, panel.folder, query))
    Heading(panel.folder ?: "Библиотека", "${panel.size}", ui::back)
    if (panel.editing) {
        Rule()
        LibraryTextField(panel, LibraryField.FILTER)
    } else {
        Tabs(LibraryTab.entries.map { it.title }, panel.tab.ordinal) { panel.switchTo(LibraryTab.entries[it]) }
        if (!panel.listingFolders) {
            Row(Modifier.fillMaxWidth().clickable { panel.key('F') }.padding(horizontal = 56.u, vertical = 25.u),
                verticalAlignment = Alignment.CenterVertically) {
                Label("F", 40, color = Accent, mono = true)
                Label(query.ifEmpty { "Поиск" }, 43, Modifier.weight(1f).padding(horizontal = 22.u),
                    color = if (query.isEmpty()) Soft else White)
                val note = when (panel.tab) {
                    LibraryTab.RECENT -> "Только из KLauncher · до $RECENT_LIMIT"
                    LibraryTab.HIDDEN -> "Скрытие не защищает доступ"
                    LibraryTab.FAVORITES -> "Избранное"
                    else -> "J/K · Выбор"
                }
                if (query.isEmpty()) Label(note, 37, color = Soft)
            }
            Rule()
        }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list) {
        if (panel.size == 0) item {
            when {
                query.isNotBlank() -> EmptyPanel("Нет совпадений", "Проверь запрос или сбрось фильтр.")
                panel.listingFolders -> EmptyPanel("Нет папок",
                    "В разделе «Все» выбери приложение и нажми G. Одинаковые названия объединяют приложения в папку.")
                panel.tab == LibraryTab.RECENT -> EmptyPanel("Нет недавних запусков",
                    "Здесь только приложения, которые ты открыл из KLauncher. История Android не читается.")
                panel.tab == LibraryTab.FAVORITES -> EmptyPanel("Нет избранных",
                    "Выбери приложение в разделе «Все» и нажми S.")
                panel.tab == LibraryTab.HIDDEN -> EmptyPanel("Нет скрытых приложений",
                    "Клавиша H убирает приложение из поиска и возвращает его обратно.")
                else -> EmptyPanel("Нет приложений", "Проверь доступность приложений и рабочего профиля.")
            }
        }
        if (panel.listingFolders) {
            itemsIndexed(panel.folders, key = { _, folder -> folder.key }) { i, folder ->
                KeyboardRow(index == i, Modifier.clickable { panel.chooseFolder(folder.key) }, 139.u) {
                    Label(folder.key, 51, Modifier.weight(1f), medium = index == i)
                    Label("${folder.value}  ›", 43, color = if (index == i) Accent else Soft)
                }
            }
        } else {
            itemsIndexed(panel.rows, key = { _, row -> row.id }) { i, row ->
                val meta = panel.item(row)
                KeyboardRow(index == i, Modifier.clickable { panel.choose(row) }, 139.u) {
                    if (row.favorite) Label("★", 48, Modifier.padding(end = 22.u), color = Accent)
                    Column(Modifier.weight(1f)) {
                        Label(row.label, 50, medium = index == i)
                        val note = listOf(meta.folder, row.originalLabel.takeIf { meta.name.isNotEmpty() }.orEmpty(),
                            meta.aliases.joinToString()).filter { it.isNotEmpty() }.joinToString(" · ")
                        Label(note.ifEmpty { row.packageName }, 36, color = Soft)
                    }
                    Label("›", 60, Modifier.padding(start = 20.u), color = if (index == i) Accent else Soft)
                }
            }
        }
    }
    Tools {
        when {
            panel.editing -> {
                Hint("Esc", "Отмена", ui::back)
                Hint("×", "Сбросить") { panel.change(""); panel.enter() }
                Hint("↵", "Готово", panel::enter)
            }
            else -> {
                if (panel.canClear) Hint("C", "Очистить") { panel.key('C') }
                else Hint("Tab", "Раздел") { panel.tab(1) }
                if (panel.size > 0) {
                    if (!panel.listingFolders) Hint("O", "Открыть") { panel.key('O') }
                    Hint("↵", if (panel.listingFolders) "В папку" else "Меню", panel::enter)
                } else Hint("Esc", "Назад", ui::back)
            }
        }
    }
}

@Composable
private fun ColumnScope.LibraryMenu(ui: Launcher, app: LaunchApp) {
    val panel = ui.library
    val meta = panel.item(app)
    val list = rememberLazyListState()
    FollowSelection(list, panel.actionIndex)
    Heading(app.label, onClick = ui::back)
    Label("${app.originalLabel} · ${app.packageName}", 39, Modifier.padding(start = 56.u, end = 56.u, bottom = 20.u),
        color = Soft)
    Rule()
    LazyColumn(Modifier.weight(1f), list) {
        itemsIndexed(LibraryAction.entries) { i, action ->
            val selected = i == panel.actionIndex
            KeyboardRow(selected, Modifier.clickable { panel.act(action) }, 122.u) {
                Label(action.letter.toString(), 42, Modifier.width(92.u), color = Accent, mono = true)
                val title = when {
                    action == LibraryAction.STAR && meta.favorite -> "Убрать из избранного"
                    action == LibraryAction.HIDE && meta.hidden -> "Вернуть в поиск"
                    else -> action.title
                }
                Label(title, 48, medium = selected)
                val value = when (action) {
                    LibraryAction.NAME -> meta.name.ifEmpty { "Исходное" }
                    LibraryAction.ALIASES -> meta.aliases.joinToString().ifEmpty { "Нет" }
                    LibraryAction.FOLDER -> meta.folder.ifEmpty { "Без папки" }
                    else -> ""
                }
                if (value.isNotEmpty()) {
                    Spacer(Modifier.weight(1f))
                    Label(value, 38, Modifier.widthIn(max = 415.u).padding(start = 24.u), color = Soft)
                }
            }
        }
    }
    Tools { Hint("Esc", "К списку", ui::back); Hint("↵", "Выбрать", panel::enter) }
}

@Composable
private fun ColumnScope.LibraryEditor(ui: Launcher, app: LaunchApp, field: LibraryField) {
    val panel = ui.library
    Heading(field.title, "${panel.draft.length} / ${field.limit}", ui::back)
    Rule()
    LibraryTextField(panel, field)
    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
        item {
            val help = when (field) {
                LibraryField.NAME -> "Оставь поле пустым, чтобы вернуть исходное название. Оно всегда доступно для поиска."
                LibraryField.ALIASES -> "До 8 вариантов для поиска через запятую. Пустое поле удалит псевдонимы."
                LibraryField.FOLDER -> "Введи название или выбери папку ниже. Пустое поле уберёт приложение из папки."
                LibraryField.FILTER -> ""
            }
            EmptyPanel(app.label, help)
        }
        if (field == LibraryField.FOLDER) {
            itemsIndexed(panel.folders) { _, folder ->
                KeyboardRow(panel.draft == folder.key, Modifier.clickable { panel.change(folder.key) }, 114.u) {
                    Label(folder.key, 45, Modifier.weight(1f))
                    Label(folder.value.toString(), 38, color = Soft)
                }
            }
        }
    }
    Tools {
        Hint("Esc", "Отмена", ui::back)
        Hint("×", "Стереть") { panel.change("") }
        Hint("↵", "Сохранить", panel::enter)
    }
}

@Composable
private fun LibraryTextField(panel: LibraryPanel, field: LibraryField) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    val text = panel.draft
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val displayed = value.takeIf { it.text == text } ?: TextFieldValue(text, TextRange(text.length))
    BasicTextField(displayed, { next ->
        value = next
        if (panel.field == field && next.text != panel.draft) panel.change(next.text)
    }, Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 30.u)
        .focusRequester(focus).launcherEditor().semantics { contentDescription = field.title },
        textStyle = TextStyle(color = White, fontSize = 52.t), cursorBrush = SolidColor(Accent), singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (panel.field == field) panel.enter() }),
        decorationBox = { input -> Box { if (text.isEmpty()) Label(field.title, 52, color = Soft); input() } },
    )
    if (panel.problem.isNotEmpty()) Label(panel.problem, 40, Modifier.padding(horizontal = 56.u, vertical = 12.u),
        color = Accent, lines = 2)
    Rule()
}
