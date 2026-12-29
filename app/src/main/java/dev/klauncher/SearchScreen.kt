package dev.klauncher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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

@Composable
internal fun SearchScreen(ui: Launcher) {
    val rows = ui.results
    val active = rows.getOrNull(ui.cursor)
    val requestAccess = ui.searchTab == SearchTab.PEOPLE && !ui.contacts.allowed
    val chooseFolder = ui.universal.filesOnly && ui.sources.folder == null
    val list = rememberLazyListState()
    FollowSelection(list, ui.cursor, Triple(ui.query, ui.searchTab, active?.index?.id))
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 56.u).heightIn(min = 152.u),
            verticalAlignment = Alignment.CenterVertically) {
            QueryField(ui, Modifier.weight(1f))
            if (ui.assigning == null) VoiceButton { ui.showVoice() }
            val status = when {
                ui.assigning != null -> "Удержание ${ui.slot.title}"
                ui.queryTooLong -> "Лимит: 512"
                ui.spoken -> ""
                requestAccess -> ""
                ui.editingQuery && ui.query.length >= 9 && (active is Entry.TaskCommand || active is Entry.Local || active is Entry.Person ||
                    ui.universal.filesOnly || ui.universal.loading) -> ""
                ui.contacts.loading || ui.universal.loading -> "Поиск…"
                ui.universal.filesOnly -> "Файлы: ${rows.size}"
                active is Entry.Tool && active.argument.isNotEmpty() -> active.kind.command.title
                active is Entry.Answer -> if (active.answer.unit.isEmpty()) "Калькулятор" else "Конвертер"
                else -> "Найдено: ${rows.size}"
            }
            if (status.isNotEmpty()) Label(status, 38, Modifier.padding(start = 16.u), color = Soft)
            if (ui.editingQuery) {
                Spacer(Modifier.width(30.u))
                Hint("↓", "К списку") { ui.editingQuery = false }
            }
        }
        if (ui.assigning == null) {
            ui.speechMillis?.let { millis ->
                Label("Проверь запрос · коснись для правки · $millis мс", 36,
                    Modifier.clickable { ui.editingQuery = true }.padding(start = 56.u, bottom = 14.u), color = Accent)
            }
            Tabs(SearchTab.entries.map { it.label }, ui.searchTab.ordinal) {
                ui.editingQuery = false
                ui.changeSearchTab(SearchTab.entries[it])
            }
            if (ui.universal.fileNotice.isNotEmpty()) {
                Label(ui.universal.fileNotice, 38, Modifier.fillMaxWidth().clickable {
                    ui.showPreferences(Section.SOURCES)
                }.padding(horizontal = 56.u, vertical = 15.u), color = Accent)
            }
        } else {
            val old = ui.power.label(ui.holds[ui.slot])
            Label(ui.contactAction?.title ?: old?.let { "Вместо $it" } ?: "Выбери приложение", 42,
                Modifier.padding(horizontal = 56.u, vertical = 24.u), color = Ink)
            Rule()
        }
        ResultList(list, slots = 5) { rowHeight ->
            if (rows.isEmpty()) item { EmptyResults(ui, requestAccess) }
            itemsIndexed(rows, key = { _, entry -> entry.index.id }) { i, row ->
                val selected = i == ui.cursor
                if (row is Entry.Local) {
                    val hit = row.hit
                    KeyboardRow(selected, Modifier.clickable { ui.select(row) }, rowHeight) {
                        Column(Modifier.weight(1f)) {
                            Label(row.title, 50, medium = selected)
                            Label(hit.subtitle(ui.now), 38, Modifier.padding(top = 6.u), color = Soft)
                        }
                        Label(hit.source.label, 37, Modifier.padding(start = 18.u),
                            color = if (selected) Accent else Ink)
                    }
                    return@itemsIndexed
                }
                if (row is Entry.TaskCommand) {
                    KeyboardRow(selected, Modifier.clickable { ui.select(row) }, rowHeight) {
                        Column(Modifier.weight(1f)) {
                            Label(row.title, 50, medium = selected, lines = 2)
                            Label(when {
                                row.argument.isNotEmpty() -> "Новая задача · Inbox"
                                row.tab == TaskTab.ALL -> "todo + текст → в Inbox"
                                else -> "Задачи"
                            }, 38, color = Soft)
                        }
                        Label("↵", 44, Modifier.padding(start = 18.u), Accent)
                    }
                    return@itemsIndexed
                }
                if (row is Entry.Tool) {
                    ToolRow(ui, row, selected, rowHeight)
                    return@itemsIndexed
                }
                if (row is Entry.Answer || row is Entry.Direct || row is Entry.Person) {
                    SmartRow(ui, row, selected, rowHeight)
                    return@itemsIndexed
                }
                if (row is Entry.Quick) {
                    val hit = row.invocation
                    val rule = hit.rule
                    KeyboardRow(selected, Modifier.combinedClickable(
                        onClick = { ui.select(row) }, onLongClick = { ui.editCommand(rule) },
                    ), rowHeight) {
                        Label(rule.prefix, 49, Modifier.widthIn(min = 140.u, max = 315.u).padding(end = 25.u),
                            color = Accent, mono = true, medium = true)
                        Column(Modifier.weight(1f)) {
                            Label(rule.title, 50, medium = selected)
                            Label(ui.commands.description(rule), 38, color = Soft)
                        }
                        val hint = if (!hit.ready) "+ ${rule.hint}" else "↵"
                        Label(hint, 38, Modifier.padding(start = 16.u), color = if (selected) Accent else Ink)
                    }
                    return@itemsIndexed
                }
                val binding = if (row is Entry.App) ui.holds.appKeys(row.app.id) else emptySet()
                val note = when (row) {
                    is Entry.App -> when {
                        binding.isNotEmpty() -> "Hold · ${binding.joinToString { it.title }}"
                        row.app.favorite -> "★ Избранное"
                        else -> "Приложение"
                    }
                    is Entry.Shortcut -> row.parent.label
                    is Entry.Sequence -> "Макрос"
                    is Entry.Action -> ToolKind.entries.firstOrNull { it.command == row.command }?.prefix
                        ?: when (row.command) {
                            Command.BACKUP -> "backup"
                            Command.TASKS -> "todo"
                            else -> "Команда"
                        }
                    else -> "Команда"
                }
                KeyboardRow(selected, Modifier.combinedClickable(
                    onClick = { ui.select(row) },
                    onLongClick = { if (row is Entry.App) ui.actionsFor(row.app) else ui.addCommand(row) },
                ), rowHeight) {
                    Label(row.title, 53, Modifier.weight(1f), medium = selected, spacing = -0.8f)
                    Label(note, 37, Modifier.widthIn(max = 346.u).padding(start = 20.u), color = Soft)
                }
            }
        }
        Tools {
            when {
                ui.assigning != null -> Hint("Alt", "Другое действие", ui::actions)
                active is Entry.Quick -> Hint("Alt", "Изменить", ui::actions)
                active is Entry.App -> Hint("Alt", "Действия", ui::actions)
                active is Entry.Local -> Hint("Alt", "Источники", ui::actions)
                active is Entry.TaskCommand -> Hint("Alt", "Задачи", ui::actions)
                active is Entry.Sequence -> Hint("Esc", "Назад", ui::back)
                active is Entry.Direct -> Hint("Alt", "Копировать", ui::actions)
                active is Entry.Answer -> Hint("Esc", "Назад", ui::back)
                active is Entry.Tool && active.argument.isNotEmpty() -> Hint("Alt", "Список", ui::actions)
                active is Entry.Tool -> Hint("Esc", "Назад", ui::back)
                active is Entry.Person || active == null -> Hint("Tab", "Фильтр") { ui.tab(1) }
                else -> Hint("Alt", "Создать команду", ui::actions)
            }
            val verb = when {
                chooseFolder -> "Источники"
                requestAccess -> if (ui.contacts.needsSettings) "Настройки" else "Дать доступ"
                ui.assigning != null -> "Назначить"
                active is Entry.Answer -> if (active.answer.unit.isBlank()) "Копировать" else "Копировать число"
                active is Entry.Person -> "Действия"
                active is Entry.Sequence -> "Просмотр"
                active is Entry.TaskCommand && active.argument.isNotEmpty() -> "В Inbox"
                active is Entry.Tool -> active.verb(ui.now)
                active is Entry.Direct -> when (active.target.kind) {
                    TargetKind.WEB -> "Открыть"
                    TargetKind.PHONE -> "Набрать"
                    TargetKind.EMAIL -> "Написать"
                }
                active is Entry.Quick -> if (active.invocation.ready) "Выполнить" else "Ввести ${active.invocation.rule.hint}"
                else -> "Открыть"
            }
            if (active != null || requestAccess || chooseFolder) Hint("↵", verb, ui::enter)
        }
    }
}

@Composable
private fun QueryField(ui: Launcher, modifier: Modifier) {
    if (!ui.editingQuery) {
        Row(modifier.clickable { ui.editingQuery = true }.horizontalScroll(rememberScrollState(), reverseScrolling = true),
            verticalAlignment = Alignment.CenterVertically) {
            Label(ui.query.ifEmpty { "Поиск" }, 88, color = if (ui.query.isEmpty()) Soft else White, spacing = -2f)
        }
        return
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    var value by remember { mutableStateOf(TextFieldValue(ui.query, TextRange(ui.query.length))) }
    val field = value.takeIf { it.text == ui.query } ?: TextFieldValue(ui.query, TextRange(ui.query.length))
    BasicTextField(field, { next ->
        value = next
        if (ui.page == Page.SEARCH && ui.editingQuery && next.text != ui.query) ui.changeQuery(next.text)
    }, modifier.focusRequester(focus).launcherEditor().semantics { contentDescription = "Запрос" },
        textStyle = TextStyle(color = White, fontSize = 72.t), cursorBrush = SolidColor(Accent), singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (ui.page == Page.SEARCH && ui.editingQuery) ui.enter() }),
        decorationBox = { input -> Box {
            if (field.text.isEmpty()) Label("Поиск", 72, color = Soft)
            input()
        } },
    )
}

@Composable
internal fun ActionScreen(ui: Launcher) {
    val app = ui.selectedApp ?: return
    Column(Modifier.fillMaxSize()) {
        Heading(app.label, onClick = ui::back)
        Rule()
        val list = rememberLazyListState()
        FollowSelection(list, ui.actionIndex)
        LazyColumn(Modifier.weight(1f), list) {
            itemsIndexed(AppAction.entries) { i, action ->
                KeyboardRow(i == ui.actionIndex, Modifier.clickable { ui.runAction(action) }) {
                    Label(action.letter.toString(), 42, Modifier.width(100.u), color = Soft, mono = true)
                    Label(action.title, 51, medium = i == ui.actionIndex)
                }
            }
        }
        Tools { Hint("Esc", "Назад", ui::back); Hint("↵", "Выбрать", ui::enter) }
    }
}

@Composable
internal fun KeyScreen(ui: Launcher, picking: Boolean) {
    Column(Modifier.fillMaxSize()) {
        Heading(if (picking) ui.selectedApp?.label.orEmpty() else "Клавиши", ui.profiles.active.title, ui::back)
        Tabs(listOf("Удержание A–Z", "Shift + A–Z"), if (ui.shifted) 1 else 0) {
            if ((it == 1) != ui.shifted) ui.tab(1)
        }
        val list = rememberLazyListState()
        FollowSelection(list, ui.keyIndex)
        LazyColumn(Modifier.weight(1f), list) {
            items(26) { i ->
                val key = 'A' + i
                val action = ui.holds[HoldSlot(key, ui.shifted)]
                val bound = ui.power.label(action)
                KeyboardRow(ui.keyIndex == i, Modifier.clickable { ui.chooseKey(key) }, 126.u) {
                    Label(key.toString(), 52, Modifier.width(125.u), mono = true)
                    Label(bound ?: "Свободно", 47, color = when {
                        action?.kind == HoldKind.PROFILE -> Accent
                        bound == null -> Soft
                        else -> White
                    })
                }
            }
        }
        Tools {
            Hint("Esc", "Назад", ui::back)
            if (!picking && ui.holds[ui.slot] != null) Hint("Del", "Снять", ui::delete)
            Hint("↵", "Выбрать", ui::enter)
        }
    }
}
