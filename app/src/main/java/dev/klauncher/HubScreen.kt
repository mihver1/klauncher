package dev.klauncher

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import dev.klauncher.hub.HubItem
import dev.klauncher.hub.HubRetention
import dev.klauncher.hub.HubScope
import dev.klauncher.hub.previewBody
import dev.klauncher.hub.previewTitle
import dev.klauncher.hub.sourceLabel
import java.time.Instant

@Composable
internal fun HubScreen(ui: Launcher) {
    val hub = ui.hubTools
    val groups = hub.groups
    val selected = ui.currentNotice
    val recipient = ui.replyTarget
    val thread = hub.expanded != null
    Column(Modifier.fillMaxSize()) {
        if (hub.pane != HubPane.LIVE) {
            HubPanel(ui)
            return@Column
        }
        val total = if (!ui.hubAllowed) "" else if (hub.privateMode) "Текст скрыт · ${groups.size}"
            else "Всего: ${groups.size}"
        Heading(if (thread) "Диалог" else "Hub", total, if (thread) ui::back else ui::home)
        if (recipient != null) {
            QuickReply(ui, recipient)
            return@Column
        }
        if (!ui.hubAllowed) {
            HubAccess(ui)
            return@Column
        }
        if (!thread) Tabs(HubTab.entries.map { it.label }, ui.hubTab.ordinal) { ui.changeHubTab(HubTab.entries[it]) }
        if (hub.editing != null) HubSearch(hub) else if (ui.hub.connected) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 56.u), verticalAlignment = Alignment.CenterVertically) {
                HubShortcut("Q", hub.filter.query.ifBlank { "Поиск" }, Modifier.weight(1f), hub::search)
                HubShortcut("M", hub.sourceLabel, Modifier.weight(1.25f), hub::sources)
                val label = when (hub.filter.scope) {
                    HubScope.FAVORITES -> "★ Ещё"
                    HubScope.IMPORTANT -> "! Ещё"
                    HubScope.ALL -> "Ещё"
                }
                Hint("O", label, hub::menu)
            }
            Rule()
        }
        val list = rememberLazyListState()
        val index = if (hub.editing != null) 0 else groups.indexOfFirst { it.first == selected }
        FollowSelection(list, if (groups.isEmpty()) -1 else index, ui.hubTab)
        ResultList(list, slots = 4) { rowHeight ->
            if (groups.isEmpty()) item {
                when {
                    !ui.hub.connected -> EmptyPanel("Подключение…", "Если Hub не открывается, проверь доступ к уведомлениям.",
                        Modifier.clickable(onClick = ui::notificationSettings))
                    hub.filtered || hub.editing != null -> EmptyPanel("Ничего не найдено", "Измени поиск или сбрось фильтры.")
                    else -> EmptyPanel("Всё спокойно", "Новых уведомлений нет.")
                }
            }
            itemsIndexed(groups, key = { _, group -> group.first.key }) { i, group ->
                val item = group.first
                KeyboardRow(index == i, Modifier.combinedClickable(
                    onClick = { hub.open(item) }, onLongClick = { ui.focusNotice(item) },
                ), rowHeight) {
                    val badge = buildList {
                        if (group.important) add("!")
                        if (group.favorite) add("★")
                        if (group.members.size > 1) add("×${group.members.size}")
                    }.joinToString(" ")
                    val time = Instant.ofEpochMilli(item.time).atZone(ui.now.zone)
                    HubPreview(hub.privateMode, item.sourceLabel, item.previewTitle, item.previewBody, clockFormat.format(time), badge)
                }
            }
        }
        val multi = groups.getOrNull(index)?.members?.size?.let { it > 1 } == true
        if (hub.editing != null) HubSearchActions(hub) else Tools {
            when {
                !ui.hub.connected -> {
                    Hint("H", "История", hub::openHistory)
                    Hint("↵", "Настроить", ui::notificationSettings)
                }
                multi -> {
                    Hint("Esc", "Назад", ui::back)
                    Hint("↵", "Уведомления", ui::enter)
                }
                selected != null -> {
                    if (hub.privateMode) Hint("P", "Показать", hub::togglePrivacy)
                    else if (selected.canReply) Hint("R", "Ответить", ui::startReply)
                    if (selected.canDismiss) Hint("D", "Убрать") { ui.dismiss() }
                    Hint("↵", "Открыть", ui::enter)
                }
                hub.filtered -> Hint("X", "Сбросить фильтры", hub::clearFilter)
                else -> Hint("Space", "Домой", ui::home)
            }
        }
    }
}

@Composable
internal fun HubShortcut(key: String, title: String, modifier: Modifier, click: () -> Unit) {
    Row(modifier.clickable(onClick = click).padding(top = 26.u, bottom = 26.u, end = 22.u),
        verticalAlignment = Alignment.CenterVertically) {
        Label(key, 38, color = Accent, mono = true)
        Label(title, 41, Modifier.padding(start = 18.u), color = Ink)
    }
}

@Composable
internal fun HubPreview(mask: Boolean, source: String, title: String, body: String, time: String, badge: String = "") {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (badge.isNotEmpty()) Label(badge, 40, Modifier.padding(end = 20.u), color = Accent, medium = true)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Label(if (mask) source else title, 47, Modifier.weight(1f, fill = false), medium = true)
                if (!mask && source != title) Label(" · $source", 37, Modifier.widthIn(max = 320.u), color = Soft)
            }
            Label(time, 35, Modifier.padding(start = 24.u), color = Soft, mono = true)
        }
        if (mask || body.isNotEmpty()) {
            Spacer(Modifier.height(7.u))
            Label(if (mask) "Текст скрыт" else body, 42, color = Ink)
        }
    }
}

@Composable
private fun ColumnScope.HubAccess(ui: Launcher) {
    Rule()
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(horizontal = 56.u, vertical = 36.u)) {
        Label("Подключить Hub", 54, medium = true)
        Spacer(Modifier.height(18.u))
        val history = if (ui.hubTools.retention == HubRetention.OFF) "История выключена."
            else "Локальная история: ${ui.hubTools.retention.label}."
        Label("Hub читает уведомления, включая личные сообщения, и отвечает только по твоей команде. $history",
            41, color = Ink, lines = Int.MAX_VALUE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Spacer(Modifier.height(40.u))
            Rule()
            Spacer(Modifier.height(32.u))
            Label("Android отказал в доступе?", 47, medium = true, lines = 2)
            Spacer(Modifier.height(16.u))
            Label("Если доверяешь сборке, открой «О приложении» → ⋮ → Allow restricted settings. Затем вернись сюда и нажми Enter.",
                41, color = Soft, lines = Int.MAX_VALUE)
            Spacer(Modifier.height(10.u))
            Hint("I", "О приложении", ui::launcherDetails)
        }
    }
    Tools {
        Hint("H", "История", ui.hubTools::openHistory)
        Hint("↵", "Настроить", ui::notificationSettings)
    }
}

@Composable
private fun ColumnScope.QuickReply(ui: Launcher, target: HubItem) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(target.key) { focus.requestFocus() }
    var value by remember(target.key) { mutableStateOf(TextFieldValue(ui.replyDraft, TextRange(ui.replyDraft.length))) }
    Rule()
    Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 56.u, vertical = 24.u)) {
        val masked = ui.hubTools.privateMode
        Label(if (masked) target.sourceLabel else target.previewTitle, 53, medium = true)
        Label(if (masked) "Текст скрыт" else target.previewBody, 43, color = Soft, lines = 2)
        Spacer(Modifier.height(30.u))
        BasicTextField(
            value = value.takeIf { it.text == ui.replyDraft } ?: TextFieldValue(ui.replyDraft, TextRange(ui.replyDraft.length)),
            onValueChange = { if (ui.replyTarget == target) { value = it; ui.replyDraft = it.text } },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).launcherEditor(),
            textStyle = TextStyle(color = White, fontSize = 49.t), cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { ui.sendReply() }), singleLine = true,
            decorationBox = { input -> Box {
                if (ui.replyDraft.isEmpty()) Label("Ответить…", 49, color = Soft)
                input()
            } },
        )
    }
    Tools { Hint("Esc", "Отмена", ui::stopReply); Hint("↵", "Отправить", ui::sendReply) }
}
