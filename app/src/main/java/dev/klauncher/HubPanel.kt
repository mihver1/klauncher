package dev.klauncher

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import dev.klauncher.hub.HISTORY_LIMIT
import dev.klauncher.hub.HubRetention
import java.time.Instant
import java.time.format.DateTimeFormatter

private val historyStamp = DateTimeFormatter.ofPattern("dd.MM HH:mm", ru)

@Composable
internal fun ColumnScope.HubPanel(ui: Launcher) {
    val hub = ui.hubTools
    if (hub.archived) LaunchedEffect(ui.now) { hub.refreshHistory() }
    when (hub.pane) {
        HubPane.LIVE -> Unit
        HubPane.HISTORY -> HistoryList(ui)
        HubPane.DETAIL -> {
            val record = hub.detail ?: return
            val stamp = historyStamp.format(Instant.ofEpochMilli(record.time).atZone(ui.now.zone))
            Heading("История", stamp, ui::back)
            Rule()
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(56.u)) {
                Label(record.app, 42, color = Accent)
                Spacer(Modifier.height(25.u))
                if (hub.privateMode) Label("Текст скрыт", 48, color = Soft) else {
                    Label(record.title, 52, medium = true, lines = Int.MAX_VALUE)
                    Spacer(Modifier.height(20.u))
                    Label(record.body, 45, color = Ink, lines = Int.MAX_VALUE)
                }
            }
            Tools {
                Hint("Esc", if (ui.fromSearch) "В поиск" else "К истории", ui::back)
                Label("Только чтение", 38, color = Soft)
            }
        }
        HubPane.CLEAR, HubPane.DISABLE -> {
            val off = hub.pane == HubPane.DISABLE
            Heading(if (off) "Выключить?" else "Очистить?", onClick = ui::back)
            Rule()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                EmptyPanel("Удалить всю историю Hub?", if (off) "Новые уведомления сохраняться не будут."
                    else "Удалятся только местные копии. Новые уведомления продолжат сохраняться.")
            }
            Tools { Hint("Esc", "Отмена", ui::back); Hint("↵", "Удалить", ui::enter) }
        }
        else -> HubChoices(ui)
    }
}

@Composable
private fun ColumnScope.HubChoices(ui: Launcher) {
    val hub = ui.hubTools
    val title = when (hub.pane) {
        HubPane.SOURCES -> "Источник"
        HubPane.TEMPLATES -> "Шаблоны"
        HubPane.RETENTION -> "Срок хранения"
        else -> "Ещё в Hub"
    }
    Heading(title, onClick = ui::back)
    Rule()
    val hint = when (hub.pane) {
        HubPane.TEMPLATES -> "Enter подставит текст. Перед отправкой его можно изменить."
        HubPane.RETENTION -> "До $HISTORY_LIMIT уведомлений с текстом из личного профиля. При отключении история удалится."
        else -> null
    }
    if (hint != null) Label(hint, 39, Modifier.padding(horizontal = 56.u, vertical = 18.u), color = Soft, lines = 4)
    val list = rememberLazyListState()
    FollowSelection(list, hub.index, hub.pane)
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list) {
        itemsIndexed(hub.choices) { i, choice ->
            KeyboardRow(i == hub.index, Modifier.clickable(onClick = choice.choose), height = 126.u) {
                if (choice.key != null) Label(choice.key.toString(), 41, Modifier.width(84.u), color = Accent, mono = true)
                Label(choice.label, 46, Modifier.weight(1f), medium = i == hub.index, lines = 2)
            }
        }
    }
    Tools {
        Hint("Esc", "Назад", ui::back)
        Hint("↵", if (hub.pane == HubPane.TEMPLATES) "В черновик" else "Выбрать", ui::enter)
    }
}

@Composable
private fun ColumnScope.HistoryList(ui: Launcher) {
    val hub = ui.hubTools
    val rows = hub.records
    val off = hub.retention == HubRetention.OFF
    Heading("История", hub.retention.label, ui::back)
    Rule()
    if (off) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            EmptyPanel("История выключена", "Можно хранить до $HISTORY_LIMIT новых уведомлений, включая личный текст. " +
                "Только на устройстве, без экспорта. Маска скрывает текст, но не выключает запись.")
        }
        Tools { Hint("Esc", "Назад", ui::back); Hint("↵", "Выбрать срок", hub::configureHistory) }
        return
    }
    if (hub.editing != null) HubSearch(hub) else {
        Row(Modifier.fillMaxWidth().padding(horizontal = 56.u), verticalAlignment = Alignment.CenterVertically) {
            HubShortcut("Q", hub.archiveQuery.ifBlank { "Поиск" }, Modifier.weight(1f), hub::search)
            HubShortcut("L", "Срок", Modifier.weight(.85f), hub::configureHistory)
            Hint("X", "Очистить", hub::askClear)
        }
        Rule()
    }
    val list = rememberLazyListState()
    val index = if (hub.editing == null) hub.index else 0
    FollowSelection(list, if (rows.isEmpty()) -1 else index)
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), list) {
        if (rows.isEmpty()) item {
            when {
                !ui.hub.connected -> EmptyPanel("Hub не подключён", "Для просмотра истории нужен доступ к уведомлениям.")
                hub.archiveQuery.isNotEmpty() || hub.editing != null -> EmptyPanel("Ничего не найдено", "Измени запрос.")
                else -> EmptyPanel("История пуста", "Здесь появятся новые уведомления. Старые уведомления не копируются.")
            }
        }
        itemsIndexed(rows, key = { _, record -> record.id }) { i, record ->
            KeyboardRow(i == index, Modifier.clickable { hub.readRecord(record) }) {
                val stamp = historyStamp.format(Instant.ofEpochMilli(record.time).atZone(ui.now.zone))
                HubPreview(hub.privateMode, record.app, record.title, record.body, stamp)
            }
        }
    }
    if (hub.editing != null) HubSearchActions(hub) else Tools {
        Hint("Esc", "Назад", ui::back)
        if (rows.isNotEmpty()) Hint("↵", "Прочитать", ui::enter)
    }
}

@Composable
internal fun HubSearch(hub: HubTools) {
    val label = if (hub.privateMode) "Поиск по приложению" else "Поиск по тексту"
    val text = hub.editing.orEmpty()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val field = value.takeIf { it.text == text } ?: TextFieldValue(text, TextRange(text.length))
    BasicTextField(field, { next ->
        value = next
        if (next.text != hub.editing) hub.change(next.text)
    }, Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 26.u)
        .focusRequester(focus).launcherEditor().semantics { contentDescription = label },
        textStyle = TextStyle(color = White, fontSize = 47.t), cursorBrush = SolidColor(Accent),
        singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { hub.enter() }),
        decorationBox = { input -> Box { if (text.isEmpty()) Label(label, 46, color = Soft); input() } },
    )
    Rule()
}

@Composable
internal fun HubSearchActions(hub: HubTools) {
    Tools {
        Hint("Esc", "Отмена") { hub.back() }
        Hint("×", "Сбросить") { hub.change(""); hub.enter() }
        Hint("↵", "Готово") { hub.enter() }
    }
}
