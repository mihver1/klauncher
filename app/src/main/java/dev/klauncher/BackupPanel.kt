package dev.klauncher

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the system picker can supply a URI. Contents and grants are never persisted. */
internal class BackupPanel(private val activity: MainActivity) {
    private enum class Step(val label: String) {
        IDLE(""), CREATE("Выбери место для копии…"), OPEN("Выбери копию…"),
        WRITE("Сохраняю копию…"), READ("Проверяю файл…"), RESTORE("Восстанавливаю настройки…"),
    }

    private val ui get() = activity.launcher
    private val create = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        picked(Step.CREATE, it)
    }
    private val select = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        picked(Step.OPEN, it)
    }
    private var job: Job? = null
    private var step by mutableStateOf(Step.IDLE)
    private var message by mutableStateOf("")
    var cursor by mutableIntStateOf(0); private set
    var preview by mutableStateOf<LauncherBackup?>(null); private set
    val current get() = LauncherBackup.portable(ui.holds.local, ui.commands.rules, ui.prefs.tint)
    val busy get() = step != Step.IDLE
    val canBack get() = step != Step.WRITE && step != Step.RESTORE
    val feedback get() = if (busy) step.label else message
    val lastIndex get() = preview?.let { it.keyCount + it.rules.size + 1 } ?: 1

    fun open() {
        cursor = 0
        preview = null
        message = ""
    }

    fun close() {
        // Dropping a review cancels reads. A confirmed commit must still finish and refresh the UI.
        if (canBack) {
            job?.cancel()
            step = Step.IDLE
        }
        preview = null
        message = ""
    }

    fun back() {
        if (!canBack) return
        if (preview == null && !busy) return ui.home()
        val exporting = step == Step.CREATE
        close()
        cursor = if (exporting) 0 else 1
        message = if (exporting) "Экспорт отменён" else "Импорт отменён. Настройки не изменены"
    }

    fun move(delta: Int): Boolean {
        if (!busy) cursor = (cursor + delta).mod(lastIndex + 1)
        return true
    }

    fun key(letter: Char): Boolean = when (letter.uppercaseChar()) {
        'J' -> move(1)
        'K' -> move(-1)
        ' ' -> { enter(); true }
        'E', 'I' -> if (preview != null) false else {
            activate(if (letter.uppercaseChar() == 'E') 0 else 1, null)
            true
        }
        else -> false
    }

    fun activate(index: Int, review: LauncherBackup?) {
        if (busy || review !== preview || index !in 0..lastIndex) return
        cursor = index
        enter()
    }

    fun enter() {
        if (busy || ui.page != Page.BACKUP) return
        val data = preview
        when {
            data == null -> pick()
            cursor == 0 -> back() // The default action on every new review is Cancel.
            cursor == lastIndex -> restore(data)
            else -> move(1)
        }
    }

    private fun pick() {
        step = if (cursor == 0) Step.CREATE else Step.OPEN
        try {
            if (step == Step.CREATE) create.launch("klauncher.json")
            else select.launch(arrayOf("application/json", "text/json", "text/plain", "application/octet-stream"))
        } catch (_: RuntimeException) {
            step = Step.IDLE
            message = "Не удалось открыть выбор файла"
        }
    }

    private fun picked(expected: Step, uri: Uri?) {
        if (step != expected || ui.page != Page.BACKUP) return ui.message("Операция прервана. Выбери файл снова")
        if (uri == null) return back()
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
            step = Step.IDLE
            message = "Выбери документ через системное приложение «Файлы»"
            return
        }
        val resolver = activity.contentResolver
        if (expected == Step.CREATE) {
            val data = current
            transfer(Step.WRITE, "Не удалось записать копию. Проверь место и доступ к файлу", {
                val bytes = data.encode()
                val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException()
                stream.use { it.write(bytes) }
            }) { message = "Копия сохранена" }
        } else {
            transfer(Step.READ, "Не удалось прочитать копию. Проверь доступ к файлу", {
                val stream = resolver.openInputStream(uri) ?: throw IOException()
                stream.use { LauncherBackup.read(it) }
            }) { data ->
                cursor = 0
                preview = data
            }
        }
    }

    private fun restore(data: LauncherBackup) {
        // Commit exactly what was reviewed, even if the provider has since changed its document.
        val profile = ui.profiles.active
        transfer(Step.RESTORE, "Не удалось сохранить настройки", { data.restore(activity.applicationContext, profile) }) {
            preview = null
            ui.message("Настройки восстановлены")
            activity.recreate()
        }
    }

    private fun <T> transfer(mode: Step, error: String, work: () -> T, finish: (T) -> Unit) {
        step = mode
        message = ""
        job = activity.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { work() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                step = Step.IDLE
                message = (e as? BackupProblem)?.feedback ?: error
                if (mode == Step.RESTORE) cursor = 0
                return@launch
            }
            step = Step.IDLE
            finish(result)
        }
    }
}
