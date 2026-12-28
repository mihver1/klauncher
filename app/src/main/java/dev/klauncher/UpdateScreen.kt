package dev.klauncher

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.klauncher.update.UpdateState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
