package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import java.time.Instant
import java.time.format.DateTimeFormatter

private val stamp = DateTimeFormatter.ofPattern("d MMM · HH:mm", ru)
private val TextShelf.title get() = if (kind == ToolKind.NOTE) "Заметка" else "Фрагмент"

@Composable
internal fun ShelfScreen(ui: Launcher) {
    val shelf = ui.shelf
    val selected = shelf.selected
    val draft = shelf.draft
    Column(Modifier.fillMaxSize()) {
        when {
            shelf.confirming -> {
                Heading(if (draft == null) "Удалить?" else "Сбросить правки?", onClick = shelf::back)
                Rule()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(56.u)) {
                    Label(draft ?: selected?.text.orEmpty(), 50, lines = 4)
                    val help = when {
                        draft != null -> "Изменения не сохранятся."
                        shelf.kind == ToolKind.CLIP -> "Исчезнет только сохранённая копия. Буфер Android не изменится."
                        else -> "Восстановить заметку не получится."
                    }
                    Label(help, 42, Modifier.padding(top = 30.u), color = Soft, lines = 3)
                }
                Tools {
                    Hint("Esc", if (draft == null) "Отмена" else "Продолжить", shelf::back)
                    Hint("↵", if (draft == null) "Удалить" else "Не сохранять", shelf::enter)
                }
            }
            draft != null -> {
                Heading(shelf.title, "${draft.length} / $SAVED_TEXT_LIMIT", shelf::back)
                Rule()
                ShelfField(shelf, draft, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 56.u, vertical = 30.u))
                if (shelf.problem.isNotEmpty()) Label(shelf.problem, 41, Modifier.padding(horizontal = 56.u, vertical = 12.u),
                    color = Accent, lines = 3)
                Tools {
                    Hint("Esc", "Отмена", shelf::back)
                    Hint("⇧↵", "Сохранить", shelf::enter)
                }
            }
            selected != null && shelf.actionIndex >= 0 -> ShelfMenu(shelf, selected)
            selected != null && shelf.reading -> {
                val date = stamp.format(Instant.ofEpochMilli(selected.modified).atZone(ui.now.zone))
                Heading(shelf.title, if (selected.pinned) "★  $date" else date, shelf::back)
                Rule()
                val scroll = rememberScrollState()
                val step = with(LocalDensity.current) { 285.u.toPx() }
                var previous by remember { mutableIntStateOf(shelf.scrollStep) }
                LaunchedEffect(shelf.scrollStep) {
                    val delta = shelf.scrollStep - previous
                    previous = shelf.scrollStep
                    if (delta != 0) scroll.scrollBy(delta * step)
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 56.u, vertical = 32.u)) {
                    Label(selected.text, 52, lines = Int.MAX_VALUE)
                }
                Tools {
                    Hint("Esc", if (ui.fromSearch) "В поиск" else "Список", shelf::back)
                    Hint("Alt", "Ещё", shelf::actions)
                    Hint("↵", "Копировать", shelf::enter)
                }
            }
            else -> ShelfList(shelf)
        }
    }
}

@Composable
private fun ColumnScope.ShelfList(shelf: TextShelf) {
    val clips = shelf.kind == ToolKind.CLIP
    val query = shelf.query
    val rows = shelf.rows
    val list = rememberLazyListState()
    val index = if (query == null) shelf.index else 0
    FollowSelection(list, if (rows.isEmpty()) -1 else index, query ?: shelf.filter)
    val count = if ((query ?: shelf.filter).isBlank()) "${rows.size} / $SHELF_CAPACITY" else "Найдено: ${rows.size}"
    Heading(shelf.kind.command.title, count, shelf::back)
    Rule()
    Row(Modifier.fillMaxWidth().padding(horizontal = 56.u).heightIn(min = 122.u),
        verticalAlignment = Alignment.CenterVertically) {
        if (query != null) ShelfField(shelf, query, Modifier.fillMaxWidth().padding(vertical = 22.u))
        else {
            Row(Modifier.weight(1f).clickable { shelf.key('F') }.padding(vertical = 28.u, horizontal = 2.u),
                verticalAlignment = Alignment.CenterVertically) {
                Label("F", 39, color = Accent, mono = true)
                Label(shelf.filter.ifEmpty { "Поиск" }, 44, Modifier.padding(horizontal = 25.u),
                    color = if (shelf.filter.isEmpty()) Soft else White)
            }
            if (clips) Hint("V", "Сохранить из буфера") { shelf.key('V') }
        }
    }
    Rule()
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list) {
        if (rows.isEmpty()) item {
            when {
                (query ?: shelf.filter).isNotBlank() -> EmptyPanel("Ничего не найдено", "Измени или сбрось фильтр.")
                clips -> EmptyPanel("Нет фрагментов",
                    "Читаем буфер только по V. Сохраняй здесь шаблоны, но не пароли и коды.")
                else -> EmptyPanel("Нет заметок", "Нажми N или набери в поиске «${shelf.kind.example}» и нажми Enter.")
            }
        }
        itemsIndexed(rows, key = { _, item -> item.id }) { i, item ->
            KeyboardRow(i == index, Modifier.combinedClickable(
                onClick = { shelf.choose(item) }, onLongClick = { shelf.choose(item, more = true) },
            )) {
                if (item.pinned) Label("★", 47, Modifier.padding(end = 22.u), color = Accent)
                Label(item.text.trim().replace('\n', ' '), 49, Modifier.weight(1f), medium = i == index, lines = 2)
                Label("›", 62, Modifier.padding(start = 22.u), color = if (i == index) Accent else Soft)
            }
        }
    }
    Tools {
        if (query != null) {
            Hint("Esc", "Отмена", shelf::back)
            Hint("×", "Сбросить") { shelf.change(""); shelf.enter() }
            Hint("↵", "Готово", shelf::enter)
        } else {
            Hint("Esc", "Назад", shelf::back)
            Hint("N", if (clips) "Вручную" else "Новая") { shelf.key('N') }
            if (rows.isNotEmpty()) Hint("Alt", "Действия", shelf::actions)
        }
    }
}

@Composable
private fun ColumnScope.ShelfMenu(shelf: TextShelf, item: SavedText) {
    val list = rememberLazyListState()
    FollowSelection(list, shelf.actionIndex)
    Heading("Действия", shelf.title, shelf::back)
    Rule()
    LazyColumn(Modifier.weight(1f), list) {
        itemsIndexed(ShelfAction.entries) { i, action ->
            KeyboardRow(i == shelf.actionIndex, Modifier.clickable { shelf.act(action) }) {
                Label(action.letter.toString(), 42, Modifier.width(100.u), color = Accent, mono = true)
                Label(if (action == ShelfAction.PIN && item.pinned) "Открепить" else action.title, 51,
                    medium = i == shelf.actionIndex)
            }
        }
    }
    Tools { Hint("Esc", "Назад", shelf::back); Hint("↵", "Выбрать", shelf::enter) }
}

@Composable
private fun ShelfField(shelf: TextShelf, text: String, modifier: Modifier) {
    val search = shelf.query != null
    val label = if (search) "Поиск" else if (shelf.kind == ToolKind.CLIP) "Текст фрагмента" else "Текст заметки"
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val field = value.takeIf { it.text == text } ?: TextFieldValue(text, TextRange(text.length))
    BasicTextField(field, { next ->
        value = next
        if (next.text != (shelf.query ?: shelf.draft)) shelf.change(next.text)
    }, modifier.focusRequester(focus).launcherEditor().semantics { contentDescription = label },
        textStyle = TextStyle(color = White, fontSize = 50.t, lineHeight = 62.t), cursorBrush = SolidColor(Accent),
        singleLine = search,
        keyboardOptions = if (search) KeyboardOptions(imeAction = ImeAction.Search) else KeyboardOptions.Default,
        keyboardActions = KeyboardActions(onSearch = { shelf.enter() }),
        decorationBox = { input -> Box { if (text.isEmpty()) Label(label, 48, color = Soft); input() } },
    )
}
