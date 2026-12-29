package dev.klauncher

import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import dev.klauncher.hub.HubHistory
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PER_SOURCE = 5

/** One live All query. A slow provider cannot hold up notes, reminders or the launch catalog. */
internal class UniversalSearch(private val activity: MainActivity, private val ui: Launcher) {
    private val sources get() = ui.sources
    private var job: Job? = null
    private var opening: Job? = null
    private var listing: Deferred<FileListing>? = null
    private var paused = false
    private var restore: String? = null
    private var hits by mutableStateOf(emptyList<Entry.Local>())
    val rows get() = if (sources.history) hits else hits.filterNot { it.hit is LocalHit.History }
    var loading by mutableStateOf(false); private set
    var filesOnly by mutableStateOf(false); private set
    var fileNotice by mutableStateOf(""); private set

    fun clear() {
        job?.cancel()
        job = null
        opening?.cancel()
        opening = null
        listing?.cancel()
        listing = null
        loading = false
        filesOnly = false
        fileNotice = ""
        hits = emptyList()
        restore = null
    }

    fun pause() {
        val selected = if (ui.page == Page.SEARCH) ui.results.getOrNull(ui.cursor) as? Entry.Local else null
        paused = true
        clear()
        if (ui.page == Page.SEARCH && selected != null) {
            restore = selected.index.id
            ui.reselect(null)
        }
    }

    fun resume() {
        paused = false
        if (ui.page == Page.SEARCH) search(restore)
    }

    fun moved() {
        restore = null
        opening?.cancel()
    }

    private fun publish(rows: List<Entry.Local>, vararg replaced: LocalSource) {
        val selected = ui.searchFocus
        hits = hits.filterNot { it.hit.source in replaced } + rows
        val target = restore?.takeIf { id -> rows.any { it.index.id == id } }
        ui.reselect(target ?: selected)
        if (target != null) restore = null
    }

    fun search(focus: String? = null, refreshing: Boolean = false) {
        val request = if (ui.page == Page.SEARCH && ui.searchTab == SearchTab.ALL && ui.assigning == null &&
            !ui.queryTooLong && !paused) localQuery(ui.query, ui.commands.rules, ui.catalogRows, sources.folder != null) else null
        if (request == null) return clear()
        job?.cancel()
        opening?.cancel()
        restore = focus
        // Do not briefly place an unrelated launch action under Enter on the minute tick.
        hits = if (!refreshing) emptyList() else hits.filter { row ->
            when (row.hit.source) {
                LocalSource.EVENT -> sources.calendar && activity.calendarGranted()
                LocalSource.HISTORY -> sources.history
                LocalSource.NOTE -> sources.notes
                LocalSource.TASK -> sources.tasks
                LocalSource.REMINDER -> sources.reminders
                LocalSource.FILE -> sources.folder != null
            }
        }
        filesOnly = request.filesOnly
        fileNotice = ""
        loading = request.ready
        if (!request.ready) return
        val terms = request.terms
        job = activity.lifecycleScope.launch {
            delay(180)
            coroutineScope {
                if (!request.filesOnly) {
                    launch {
                        val local = localRecords(terms)
                        ensureActive()
                        publish(local.map(Entry::Local), LocalSource.NOTE, LocalSource.REMINDER, LocalSource.HISTORY, LocalSource.TASK)
                    }
                    if (sources.calendar && activity.calendarGranted()) launch {
                        val events = activity.searchMeetings(terms, ui.now, ui.prefs.selected, PER_SOURCE)
                        ensureActive()
                        val found = if (activity.calendarGranted()) events else emptyList()
                        publish(found.map { Entry.Local(LocalHit.Event(it)) }, LocalSource.EVENT)
                    }
                }
                if (sources.folder != null) launch {
                    // Keep only metadata, only across keystrokes in this foreground search.
                    val scan = listing ?: activity.lifecycleScope.async { sources.files.list() }.also { listing = it }
                    val result = scan.await()
                    val files = withContext(Dispatchers.Default) {
                        result.files.filter { matchesUniversal(it.name, terms) }
                            .sortedWith(compareBy({ !it.name.startsWith(terms.first(), true) }, { it.name.lowercase() }))
                    }
                    ensureActive()
                    val limit = if (request.filesOnly) 50 else PER_SOURCE
                    sources.fileStatus = when {
                        result.unavailable -> "Нет доступа. Выбери папку заново"
                        result.truncated -> "Показана часть папки · сузь область"
                        else -> ""
                    }
                    fileNotice = when {
                        request.filesOnly && files.size > limit -> "Первые $limit файлов · уточни имя"
                        else -> sources.fileStatus
                    }
                    publish(files.take(limit).map { Entry.Local(LocalHit.Document(it)) }, LocalSource.FILE)
                }
            }
            ensureActive()
            loading = false
            restore = null
        }
    }

    private suspend fun localRecords(terms: List<String>): List<LocalHit> {
        val notes = sources.notes
        val alarms = sources.reminders
        val history = sources.history
        val tasks = if (sources.tasks) ui.tasks.store.items else emptyList()
        return withContext(Dispatchers.IO) {
            buildList {
                tasks.asSequence().filter { matchesUniversal("${it.title} ${it.body}", terms) }
                    .take(PER_SOURCE).forEach { add(LocalHit.Task(it.id, it.title, it.status.label)) }
                if (notes) ui.shelf.matches(ToolKind.NOTE, terms.joinToString(" ")).take(PER_SOURCE)
                    .forEach { add(LocalHit.Note(it, terms)) }
                if (alarms) ToolAlarms(activity).active().asSequence()
                    .filter { !it.timer && matchesUniversal(it.title, terms) }
                    .take(PER_SOURCE).forEach { add(LocalHit.Reminder(it)) }
                if (history) HubHistory(activity).read().asSequence()
                    .filter { matchesUniversal("${it.app} ${it.title} ${it.body}", terms) }
                    .take(PER_SOURCE).forEach { add(LocalHit.History(it, terms)) }
            }
        }
    }

    fun refresh() {
        if (paused || ui.page != Page.SEARCH || ui.searchTab != SearchTab.ALL) return
        val key = ui.searchFocus
        search(key, refreshing = true)
        ui.reselect(key)
    }

    fun view(row: Entry.Local, file: FoundFile) {
        if (opening?.isActive == true) return
        opening = activity.lifecycleScope.launch {
            val intent = withContext(Dispatchers.IO) { sources.files.view(file) }
            ensureActive()
            if (ui.page != Page.SEARCH || row !in ui.results) return@launch
            if (intent != null) ui.viewDocument(intent) else {
                ui.message("Файл недоступен. Проверь папку в источниках поиска")
                listing = null
                search()
                ui.reselect(null)
            }
        }
    }
}
