package dev.klauncher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.klauncher.update.UpdateState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

internal fun updateOptions(ui: Launcher): List<Choice> = buildList {
    val state = ui.updates
    val release = state.release
    if (state.online) {
        if (release != null) {
            val version = release.version
            if (state.downloaded) {
                if (state.permitted) add(Choice("Установить $version", "С подтверждением Android", activate = state::install))
                else add(Choice("Разрешить установку", "Затем вернись и нажми «Установить»", activate = state::install))
            } else {
                val size = "%.1f МБ".format(ru, release.size / 1_000_000.0)
                add(Choice("Скачать $version", "Проверить файл и подпись", note = size, activate = state::download))
            }
            if (release.notes.isNotBlank()) {
                val preview = release.notes.substringBefore('\n').removePrefix("• ")
                add(Choice("Что нового", preview, activate = state::showNotes))
            }
        }
        add(Choice("Проверить сейчас", activate = state::refresh))
        add(Choice("Автопроверка", "Раз в сутки при открытом лаунчере", checked = state.automatic,
            activate = state::toggleAutomatic))
        if (state.automatic) add(Choice("Загружать APK заранее", "Только в безлимитной сети",
            checked = state.preload, activate = state::togglePreload))
    }
    if (state.downloaded) {
        val detail = if (state.preload) "Автозагрузка отключится" else "Можно будет скачать снова"
        add(Choice("Удалить APK", detail, activate = state::clearDownload))
    }
    add(Choice("Открыть релизы", if (state.online) "mihver1/klauncher" else "Выбери APK с пометкой offline",
        note = "GitHub", activate = ui::releases))
}

@Composable
internal fun UpdateNotes(state: UpdateState) {
    if (!state.readingNotes) return
    val release = state.release ?: return
    Dialog(onDismissRequest = state::hideNotes, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = remember { FocusRequester() }
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        fun page(direction: Int) {
            scope.launch { scroll.scrollBy(direction * scroll.viewportSize * .75f) }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(Modifier.fillMaxWidth(.92f).heightIn(max = 920.u).background(Background).border(2.u, Line)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown, Key.PageDown, Key.J -> page(1)
                    Key.DirectionUp, Key.PageUp, Key.K -> page(-1)
                    Key.Escape, Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> state.hideNotes()
                    else -> return@onPreviewKeyEvent false
                }
                true
            }.focusRequester(focus).focusable()) {
            Label("Что нового в ${release.version}", 61, Modifier.padding(horizontal = 56.u, vertical = 32.u),
                color = Accent, medium = true, lines = 2)
            Rule()
            Label(release.notes, 46, Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll)
                .padding(horizontal = 56.u, vertical = 36.u), lines = Int.MAX_VALUE)
            Tools {
                Hint("Esc", "Закрыть", state::hideNotes)
                if (scroll.maxValue > 0) {
                    Hint("K", "Вверх") { page(-1) }
                    Hint("J", "Вниз") { page(1) }
                }
            }
        }
    }
}

@Composable
internal fun UpdateSummary(state: UpdateState) {
    val version = state.release?.version
    val title = when {
        state.busy -> state.progress
        state.problem.isNotEmpty() -> "Не удалось завершить"
        !state.online -> "Сборка Offline"
        version != null && state.downloaded -> "Версия $version загружена"
        version != null -> "Доступна версия $version"
        state.checkedAt > 0 -> "Установлена свежая версия"
        state.automatic -> "Автопроверка включена"
        else -> "Обновления из GitHub"
    }
    val details = when {
        state.problem.isNotEmpty() -> state.problem
        !state.online -> "Без сетевого доступа. Открой GitHub в браузере и скачай обновление вручную."
        state.downloaded -> "Установку всегда подтверждаешь ты в системном окне Android."
        state.checkedAt > 0 -> "Проверено: " + DateTimeFormatter.ofPattern("d MMMM, HH:mm", ru)
            .format(Instant.ofEpochMilli(state.checkedAt).atZone(ZoneId.systemDefault()))
        else -> "Проверь, есть ли новая версия, или включи автопроверку. Вход в GitHub не нужен."
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 30.u)) {
        Label(title, 54, medium = true, color = Accent, lines = 2)
        Label(details, 40, Modifier.padding(top = 12.u), color = Ink, lines = 4)
    }
    Rule()
}
