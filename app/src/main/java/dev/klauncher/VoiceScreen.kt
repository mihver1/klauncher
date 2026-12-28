package dev.klauncher

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay

@Composable
internal fun VoiceButton(onClick: () -> Unit) {
    val color = Accent
    Box(Modifier.size(128.u).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "Голосовой ввод" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(66.u)) {
            val u = size.width / 24
            drawRoundRect(color, Offset(8 * u, u), Size(8 * u, 14 * u), CornerRadius(4 * u))
            drawArc(color, 0f, 180f, false, Offset(4 * u, 3 * u), Size(16 * u, 16 * u),
                style = Stroke(2 * u, cap = StrokeCap.Round))
            drawLine(color, Offset(12 * u, 19 * u), Offset(12 * u, 23 * u), 2 * u, StrokeCap.Round)
        }
    }
}

@Composable
internal fun VoiceScreen(ui: Launcher) {
    val voice = ui.voice
    val step = voice.step
    val ready = step == VoiceStep.READY
    val removing = step == VoiceStep.REMOVE
    Column(Modifier.fillMaxSize()) {
        Heading("Голосовой ввод", "RU · GigaAM", ui::back)
        Rule()
        if (ready || removing) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 56.u, vertical = 38.u)) {
                    val title = when {
                        removing -> "Удалить модель с телефона?"
                        !voice.installed -> "GigaAM v3 · 214 МиБ"
                        !voice.allowed -> "Остался доступ к микрофону"
                        else -> "Удерживай Enter на главном"
                    }
                    Label(title, 54, medium = true, lines = 2)
                    val body = when {
                        removing -> "Освободится 214 МиБ. Заметки, таймеры и исходный файл останутся."
                        !voice.installed -> "Скачай модель или перенеси её с компьютера. Затем выбери файл. " +
                            "Речь распознаётся на телефоне, без отправки записи."
                        !voice.allowed -> "Запись до 15 секунд, только по твоей команде. Звук не сохраняется и не отправляется."
                        else -> "Скажи «Поставь таймер на двадцать минут» и отпусти клавишу. " +
                            "Или начни запись здесь. Сначала увидишь запрос."
                    }
                    Label(body, 42, Modifier.padding(top = 16.u), color = Ink, lines = 5)
                    if (voice.feedback.isNotEmpty() && !removing) {
                        Label(voice.feedback, 39, Modifier.padding(top = 20.u), color = Accent, lines = 3)
                    }
                }
                Rule()
                val primaryInfo = when {
                    removing -> "Вернуться без изменений"
                    !voice.installed -> "Hugging Face · ${VoiceModel.NAME}"
                    !voice.allowed -> "После разрешения нажми Enter для записи"
                    else -> "До 15 с · ещё один Enter — закончить"
                }
                VoiceAction(ui, 0, voice.primary, primaryInfo)
                when {
                    removing -> VoiceAction(ui, 1, "Удалить", "Для голоса понадобится повторный импорт")
                    voice.installed -> VoiceAction(ui, 1, "Удалить модель", "GigaAM v3 CTC · INT8 · 214 МиБ")
                    else -> VoiceAction(ui, 1, "Выбрать файл", "Импорт в KLauncher с проверкой SHA-256")
                }
            }
        } else {
            VoiceProgress(voice)
        }
        Tools {
            Hint("Esc", if (ready) "Назад" else "Отмена", ui::back)
            if (ready || removing) Hint("↵", "Выбрать", ui::enter)
            if (step == VoiceStep.RECORD && !voice.held) Hint("↵", "Готово", ui::enter)
        }
    }
}

@Composable
private fun VoiceAction(ui: Launcher, index: Int, title: String, info: String) {
    val selected = ui.voice.cursor == index
    KeyboardRow(selected, Modifier.clickable { ui.voice.enter(index) }, 162.u) {
        Column(Modifier.weight(1f)) {
            Label(title, 50, medium = selected)
            Label(info, 37, Modifier.padding(top = 6.u), color = Soft, lines = 2)
        }
        if (selected) Label("↵", 49, Modifier.padding(start = 16.u), color = Accent)
    }
}

@Composable
private fun ColumnScope.VoiceProgress(voice: VoicePanel) {
    val step = voice.step
    val recording = step == VoiceStep.RECORD
    var seconds by remember(voice.started) { mutableIntStateOf(0) }
    LaunchedEffect(step, voice.started) {
        while (recording && seconds < 15) {
            seconds = ((SystemClock.elapsedRealtime() - voice.started) / 1000L).toInt().coerceIn(0, 15)
            delay(200)
        }
    }
    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 56.u),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (recording) {
            Box(Modifier.size(44.u).background(Accent, CircleShape))
        } else CircularProgressIndicator(Modifier.size(78.u), color = Accent)
        val title = when (step) {
            VoiceStep.INSTALL -> "Импорт · ${voice.percent}%"
            VoiceStep.RECORD -> "Слушаю · ${seconds} / 15 с"
            VoiceStep.DECODE -> "Распознаю…"
            VoiceStep.PERMISSION -> "Доступ к микрофону"
            else -> "Выбери модель"
        }
        Label(title, 70, Modifier.padding(vertical = 32.u), medium = true)
        val detail = when {
            recording && voice.held -> "Отпусти Enter, чтобы закончить"
            recording -> "Нажми «Готово», когда закончишь"
            step == VoiceStep.INSTALL -> "Проверяю размер и SHA-256"
            else -> "На телефоне · без отправки аудио"
        }
        Label(detail, 43, color = Soft, lines = 2)
    }
}
