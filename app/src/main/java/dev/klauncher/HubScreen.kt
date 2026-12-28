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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import dev.klauncher.hub.HubItem
import java.time.Instant

@Composable
internal fun HubScreen(ui: Launcher) {
    val notices = ui.notices
    val selected = ui.currentNotice
    val recipient = ui.replyTarget
    Column(Modifier.fillMaxSize()) {
        Heading("Hub", if (ui.hubAllowed) "Всего: ${notices.size}" else "", ui::home)
        if (recipient != null) {
            QuickReply(ui, recipient)
            return@Column
        }
        if (!ui.hubAllowed) {
            HubAccess(ui)
            return@Column
        }
        Tabs(HubTab.entries.map { it.label }, ui.hubTab.ordinal) { ui.changeHubTab(HubTab.entries[it]) }
        val list = rememberLazyListState()
        FollowSelection(list, notices.indexOf(selected), ui.hubTab)
        ResultList(list, slots = 4) { rowHeight ->
            if (notices.isEmpty()) item {
                if (ui.hub.connected) EmptyPanel("Всё спокойно", "Новых уведомлений нет.")
                else EmptyPanel("Подключение…", "Если Hub не открывается, проверь доступ к уведомлениям.",
                    Modifier.clickable(onClick = ui::notificationSettings))
            }
            itemsIndexed(notices, key = { _, n -> n.key }) { _, item ->
                KeyboardRow(selected?.key == item.key, Modifier.combinedClickable(
                    onClick = { ui.openNotice(item) }, onLongClick = { ui.focusNotice(item) },
                ), rowHeight) {
                    Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Label(item.title, 51, Modifier.weight(1f, fill = false), medium = true)
                                if (item.title != item.app) {
                                    Label(" · ${item.app}", 38, Modifier.widthIn(max = 320.u), color = Soft)
                                }
                            }
                            val time = Instant.ofEpochMilli(item.time).atZone(ui.now.zone)
                            Label(clockFormat.format(time), 36, Modifier.padding(start = 28.u), color = Soft, mono = true)
                        }
                        if (item.body.isNotEmpty()) {
                            Spacer(Modifier.height(7.u))
                            Label(item.body, 45, color = Ink)
                        }
                    }
                }
            }
        }
        Tools {
            if (selected?.canReply == true) Hint("R", "Ответить", ui::startReply)
            if (selected?.canDismiss == true) Hint("D", "Убрать") { ui.dismiss() }
            if (selected != null) Hint("↵", "Открыть", ui::enter)
            else Hint("Space", "Домой", ui::home)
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
        Label("Hub сможет читать уведомления, в том числе личные сообщения, и отвечать по твоей команде. История не сохраняется.",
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
        Hint("Space", "Домой", ui::home)
        Hint("↵", "Настроить", ui::notificationSettings)
    }
}

@Composable
private fun ColumnScope.QuickReply(ui: Launcher, target: HubItem) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(target.key) { focus.requestFocus() }
    Rule()
    Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 56.u, vertical = 24.u)) {
        Label(target.title, 53, medium = true)
        Label(target.body, 43, color = Soft, lines = 2)
        Spacer(Modifier.height(30.u))
        BasicTextField(
            value = ui.replyDraft, onValueChange = { ui.replyDraft = it },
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
