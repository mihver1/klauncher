package dev.klauncher.update

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DAY = 24L * 60 * 60 * 1000
private const val RETRY = 60L * 60 * 1000
private fun due(now: Long, last: Long, interval: Long) = last <= 0 || now < last || now - last >= interval

/** A launcher already has a visible-only clock. No background service, alarm or unsolicited installer. */
internal class UpdateState(
    private val activity: ComponentActivity,
    private val services: UpdateServices? = platformUpdates(activity.applicationContext),
    private val clock: () -> Long = System::currentTimeMillis,
    private val freeNetwork: () -> Boolean = { unmetered(activity.applicationContext) },
) {
    private val cache = UpdateCache(activity.applicationContext)
    private val prefs = cache.prefs
    val online get() = services != null
    var automatic by mutableStateOf(online && prefs.getBoolean("auto", false)); private set
    var preload by mutableStateOf(automatic && prefs.getBoolean("preload", false)); private set
    var release by mutableStateOf(if (online) cache.restore() else null); private set
    var checkedAt by mutableLongStateOf(if (online) cache.checkedAt else 0); private set
    var downloaded by mutableStateOf(false); private set
    var permitted by mutableStateOf(false); private set
    var readingNotes by mutableStateOf(false); private set
    var progress by mutableStateOf(""); private set
    var problem by mutableStateOf(""); private set
    val busy get() = progress.isNotEmpty()
    private var handoff: Job? = null
    private var restoring: Job? = null
    private var restored = false

    fun showNotes() { readingNotes = !release?.notes.isNullOrBlank() }
    fun hideNotes() { readingNotes = false }

    fun leave() {
        hideNotes()
        handoff?.cancel()
    }

    fun toggleAutomatic() {
        if (!online || busy) return
        automatic = !automatic
        if (!automatic) preload = false
        prefs.edit { putBoolean("auto", automatic); putBoolean("preload", preload) }
        if (automatic) tick()
    }

    fun togglePreload() {
        if (!automatic || busy) return
        preload = !preload
        prefs.edit { putBoolean("preload", preload) }
        if (preload) tick()
    }

    fun refreshPermission() {
        permitted = downloaded && services?.gate?.canInstall() == true
    }

    fun tick() {
        if (!online || busy || restoring?.isActive == true || !visible()) return
        if (!restored) {
            restored = true
            val prior = release
            restoring = activity.lifecycleScope.launch {
                val exists = withContext(Dispatchers.IO) {
                    cache.discardExcept(prior)
                    prior != null && cache.cached(prior)
                }
                restoring = null
                if (!busy && release == prior) {
                    downloaded = exists
                    refreshPermission()
                    tick()
                }
            }
            return
        }
        if (!automatic) return
        val now = clock()
        val attempt = prefs.getLong("attempt", 0)
        if (due(now, attempt, DAY)) refresh()
        // A failed check must not trigger an automatic download from an older catalog.
        else if (preload && checkedAt == attempt && release != null && !downloaded &&
            due(now, prefs.getLong("download", 0), RETRY) && freeNetwork()) download()
    }

    private fun visible() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun refresh() {
        if (!online || busy) return
        prefs.edit { putLong("attempt", clock()) }
        work("Проверяю GitHub…") { backend ->
            val latest = withContext(Dispatchers.IO) { backend.feed.latest() }
            checkedAt = clock()
            if (latest != release) {
                hideNotes()
                prefs.edit { remove("download") }
            }
            cache.record(latest, checkedAt)
            release = latest
            restored = true
            downloaded = withContext(Dispatchers.IO) {
                cache.discardExcept(latest)
                latest != null && cache.cached(latest)
            }
            refreshPermission()
            if (preload && latest != null && !downloaded && visible() && freeNetwork()) fetch(backend, latest)
        }
    }

    fun download() {
        val latest = release ?: return
        if (!downloaded) work("Скачиваю APK…") { fetch(it, latest) }
    }

    private suspend fun fetch(backend: UpdateServices, latest: Release) {
        prefs.edit { putLong("download", clock()) }
        progress = "Скачиваю и проверяю APK…"
        withContext(Dispatchers.IO) { cache.fetch(backend, latest) }
        downloaded = true
        refreshPermission()
    }

    /** Always revalidate the cached file, even after a successful download or a system settings trip. */
    fun install() {
        val latest = release ?: return
        if (!downloaded || busy) return
        handoff = work("Проверяю подпись…") { backend ->
            val file = cache.file(latest)
            try {
                withContext(Dispatchers.IO) { backend.gate.validate(file, latest) }
            } catch (e: UpdateError) {
                downloaded = false
                withContext(Dispatchers.IO) { file.delete() }
                throw e
            }
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@work
            refreshPermission()
            if (permitted) backend.gate.launch(activity, file) else backend.gate.requestPermission(activity)
        }
    }

    fun clearDownload() {
        val latest = release ?: return
        if (!downloaded || busy) return
        preload = false
        prefs.edit { putBoolean("preload", false) }
        work("Удаляю APK…") {
            withContext(Dispatchers.IO) {
                val file = cache.file(latest)
                if (file.exists() && !file.delete()) throw UpdateError(UpdateIssue.STORAGE)
            }
            downloaded = false
            permitted = false
        }
    }

    private fun work(label: String, block: suspend (UpdateServices) -> Unit): Job? {
        val backend = services ?: return null
        if (busy) return null
        progress = label
        problem = ""
        return activity.lifecycleScope.launch {
            try {
                // Finish pruning the previous catalog before saving a new download.
                restoring?.join()
                block(backend)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpdateError) {
                problem = e.issue.message
            } catch (_: Exception) {
                // Transport errors can contain a signed URL. Do not log or display them.
                problem = "Операция не удалась. Повтори попытку или открой релизы вручную."
            } finally {
                progress = ""
            }
        }
    }
}
