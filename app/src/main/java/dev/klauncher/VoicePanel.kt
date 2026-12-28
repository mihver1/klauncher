package dev.klauncher

import android.Manifest
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class VoiceStep { READY, PICK, INSTALL, PERMISSION, RECORD, DECODE, REMOVE }

/** All transitions run on Main. Only a fresh user gesture in a focused activity can open audio. */
internal class VoicePanel(
    private val activity: MainActivity,
    private val model: VoiceModel = VoiceModel(activity.noBackupFilesDir),
    private val capture: () -> VoiceCapture = { VoiceCapture() },
    private val decode: suspend (File, ShortArray) -> String = GigaRecognizer::recognize,
) {
    private val ui get() = activity.launcher
    private var job: Job? = null
    private var input: VoiceCapture? = null
    private var settings = false
    var step by mutableStateOf(VoiceStep.READY); private set
    var installed by mutableStateOf(false); private set
    var allowed by mutableStateOf(false); private set
    var feedback by mutableStateOf(""); private set
    var cursor by mutableIntStateOf(0); private set
    var held by mutableStateOf(false); private set
    var started by mutableLongStateOf(0L); private set
    var percent by mutableIntStateOf(0); private set

    val primary get() = when {
        step == VoiceStep.REMOVE -> "Оставить модель"
        !installed -> "Скачать в браузере"
        allowed -> "Записать фразу"
        settings -> "Настройки микрофона"
        else -> "Разрешить микрофон"
    }

    fun refresh() {
        allowed = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (allowed) settings = false
    }

    fun open(hold: Boolean) {
        close()
        refresh()
        installed = model.installed
        if (hold && installed && allowed) record(true)
    }

    fun close() {
        job?.cancel()
        job = null
        input = null
        step = VoiceStep.READY
        held = false
        feedback = ""
        cursor = 0
    }

    fun interrupt() {
        if (step == VoiceStep.RECORD || step == VoiceStep.DECODE) {
            close()
            feedback = "Отменено. Нажми Enter, чтобы начать заново"
        }
    }

    fun release(cancelled: Boolean) {
        if (!held) return
        if (cancelled) interrupt() else input?.stop()
    }

    fun move(delta: Int): Boolean {
        if (step == VoiceStep.READY || step == VoiceStep.REMOVE) cursor = (cursor + delta).mod(2)
        return true
    }

    fun back() {
        if (step == VoiceStep.REMOVE) close() else ui.leaveVoice()
    }

    fun enter(index: Int = cursor) {
        if (ui.page != Page.VOICE) return
        when (step) {
            VoiceStep.RECORD -> if (!held) input?.stop()
            VoiceStep.REMOVE -> {
                close()
                if (index == 1) {
                    installed = !model.file.delete() && model.installed
                    feedback = if (installed) "Не удалось удалить модель" else "Модель удалена из KLauncher"
                }
            }
            VoiceStep.READY -> {
                cursor = index
                feedback = ""
                refresh()
                when {
                    !installed && index == 0 -> ui.downloadVoiceModel()
                    !installed -> {
                        step = VoiceStep.PICK
                        try { activity.pickVoiceModel() } catch (_: RuntimeException) {
                            step = VoiceStep.READY
                            feedback = "Не удалось открыть приложение «Файлы»"
                        }
                    }
                    index == 1 -> { step = VoiceStep.REMOVE; cursor = 0 }
                    allowed -> record(false)
                    settings -> ui.launcherDetails()
                    else -> {
                        step = VoiceStep.PERMISSION
                        activity.askMicrophone()
                    }
                }
            }
            else -> Unit
        }
    }

    fun permissionResult(granted: Boolean) {
        if (step != VoiceStep.PERMISSION || ui.page != Page.VOICE) return
        step = VoiceStep.READY
        refresh()
        settings = !granted && !activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        feedback = if (granted) "Доступ есть. Нажми Enter для записи" else "Нет доступа к микрофону"
        // Never start recording on a delayed system callback.
    }

    fun picked(uri: Uri?) {
        if (step != VoiceStep.PICK || ui.page != Page.VOICE) return
        step = VoiceStep.READY
        if (uri == null) return
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
            feedback = "Выбери локальный файл через «Файлы»"
            return
        }
        step = VoiceStep.INSTALL
        percent = 0
        job = activity.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val stream = checkNotNull(activity.contentResolver.openInputStream(uri))
                    stream.use { model.install(it) { value -> withContext(Dispatchers.Main) { percent = value } } }
                }
                ensureActive()
                installed = model.installed
                cursor = 0
                "Модель проверена и установлена"
            } catch (e: CancellationException) {
                throw e
            } catch (_: VoiceModel.WrongModel) {
                "Размер или SHA-256 не совпадает. Нужен ${VoiceModel.NAME}"
            } catch (_: Exception) {
                "Ошибка импорта. Проверь файл и свободное место"
            }
            ensureActive()
            feedback = result
            job = null
            step = VoiceStep.READY
        }
    }

    private fun record(hold: Boolean) {
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !activity.hasWindowFocus()) {
            feedback = "Вернись в KLauncher и начни запись заново"
            return
        }
        val mic = capture()
        held = hold
        started = SystemClock.elapsedRealtime()
        step = VoiceStep.RECORD
        input = mic
        job = activity.lifecycleScope.launch {
            val result = try {
                val audio = mic.record()
                try {
                    ensureActive()
                    input = null
                    step = VoiceStep.DECODE
                    val start = SystemClock.elapsedRealtime()
                    val text = decode(model.file, audio)
                    text to (SystemClock.elapsedRealtime() - start)
                } finally {
                    audio.fill(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                refresh()
                feedback = if (step == VoiceStep.RECORD) "Микрофон недоступен. Проверь доступ и повтори"
                    else "Не удалось распознать. Попробуй переустановить модель"
                null
            } catch (_: LinkageError) {
                ensureActive()
                feedback = "Движок распознавания недоступен на устройстве"
                null
            }
            ensureActive()
            input = null
            held = false
            step = VoiceStep.READY
            job = null
            if (result != null) {
                val (text, millis) = result
                if (text.isBlank()) feedback = "Не расслышал. Попробуй ещё раз"
                else ui.previewSpeech(text, millis)
            }
        }
    }
}
