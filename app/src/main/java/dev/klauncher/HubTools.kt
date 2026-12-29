package dev.klauncher

import android.content.Context
import android.view.KeyEvent
import android.view.KeyEvent.*
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import dev.klauncher.hub.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal enum class HubPane { LIVE, TOOLS, SOURCES, TEMPLATES, HISTORY, RETENTION, CLEAR, DISABLE, DETAIL }
internal data class HubChoice(val key: Char?, val label: String, val choose: () -> Unit)

/** Navigation shared by the physical keyboard and touch. Only the live list exposes HubItems. */
internal class HubTools(activity: MainActivity, private val ui: Launcher) {
    private val prefs = activity.getSharedPreferences("hub_flags", Context.MODE_PRIVATE)
    private val history = HubHistory(activity)
    private fun flags(name: String) = prefs.getStringSet(name, emptySet()).orEmpty().toSet()
    private var marks by mutableStateOf(HubMarks(flags("apps"), flags("threads"), flags("important")))
    var privateMode by mutableStateOf(prefs.getBoolean("masked", false)); private set
    var pane by mutableStateOf(HubPane.LIVE); private set
    var filter by mutableStateOf(HubFilter()); private set
    var expanded by mutableStateOf<HubThread?>(null); private set
    var editing by mutableStateOf<String?>(null); private set
    var index by mutableIntStateOf(0); private set
    private var target by mutableStateOf<HubItem?>(null)
    var retention by mutableStateOf(history.retention); private set
    var archiveQuery by mutableStateOf(""); private set
    private var saved by mutableStateOf(emptyList<HubRecord>())
    private var detailId by mutableStateOf<String?>(null)
    val detail get() = saved.find { it.id == detailId }
    val archived get() = pane in setOf(HubPane.HISTORY, HubPane.RETENTION, HubPane.CLEAR, HubPane.DISABLE, HubPane.DETAIL)
    val records by derivedStateOf {
        val terms = (editing ?: archiveQuery).hubTerms()
        saved.filter { terms.matchesHub(it.app, it.title, it.body, privateMode) }
    }
    val groups by derivedStateOf {
        if (!ui.hub.connected || archived) emptyList() else {
            val items = ui.hub.items.filter { ui.hubTab == HubTab.ALL || it.isPerson == (ui.hubTab == HubTab.PEOPLE) }
            hubGroups(items, filter.copy(query = editing ?: filter.query), marks, privateMode, expanded)
        }
    }
    val notices by derivedStateOf { groups.map { it.first } }
    val homeItems by derivedStateOf {
        val inbox = ui.profiles.inbox
        when (inbox) {
            ProfileInbox.ALL -> ui.hub.items
            ProfileInbox.PEOPLE -> ui.hub.items.filter { it.isPerson }
            ProfileInbox.OTHER -> ui.hub.items.filterNot { it.isPerson }
            ProfileInbox.FAVORITES -> ui.hub.items.filter(marks::favorite)
            ProfileInbox.IMPORTANT -> ui.hub.items.filter(marks::important)
        }
    }

    fun openInbox(inbox: ProfileInbox) { filter = HubFilter(scope = inbox.scope) }

    val sourceLabel get() = ui.hub.items.firstOrNull { it.source == filter.source }?.sourceLabel
        ?: filter.source?.packageName ?: "Источник"
    val filtered get() = filter != HubFilter()

    init {
        // Also expire stored data on startup when notification access has since been revoked.
        if (retention != HubRetention.OFF) activity.lifecycleScope.launch(Dispatchers.IO) { history.read() }
    }

    fun changed() {
        if (!ui.hub.connected) {
            if (archived) refreshHistory() else reset()
            return
        }
        if (marks.important.isNotEmpty()) {
            val live = marks.important.intersect(ui.hub.items.map { it.versionId }.toSet())
            if (live != marks.important) save(marks.copy(important = live))
        }
        if (archived) refreshHistory()
        if (pane == HubPane.SOURCES) index = index.coerceAtMost(choices.lastIndex)
        if (expanded != null && ui.hub.items.none { it.thread == expanded }) expanded = null
    }

    fun reset() {
        show(HubPane.LIVE)
        filter = HubFilter()
        expanded = null
    }

    private fun show(next: HubPane) {
        pane = next
        editing = null
        index = 0
        detailId = null
        if (next != HubPane.TOOLS && next != HubPane.TEMPLATES) target = null
        if (!archived) {
            saved = emptyList()
            archiveQuery = ""
        }
    }

    fun back(): Boolean {
        when {
            ui.replyTarget != null -> return false
            editing != null -> editing = null
            (pane == HubPane.DETAIL || pane == HubPane.HISTORY) && ui.backToSearch() -> Unit
            pane == HubPane.DETAIL -> pane = HubPane.HISTORY
            pane == HubPane.RETENTION || pane == HubPane.CLEAR || pane == HubPane.DISABLE -> show(HubPane.HISTORY)
            pane == HubPane.HISTORY && archiveQuery.isNotEmpty() -> { archiveQuery = ""; index = 0 }
            pane != HubPane.LIVE -> show(HubPane.LIVE)
            expanded != null -> {
                val thread = expanded
                expanded = null
                notices.find { it.thread == thread }?.let(ui::focusNotice)
            }
            filtered -> clearFilter()
            else -> return false
        }
        return true
    }

    fun move(delta: Int): Boolean {
        if (editing != null) return true
        if (pane == HubPane.LIVE) return false
        val size = if (pane == HubPane.HISTORY) records.size else choices.size
        index = (index + delta).mod(size.coerceAtLeast(1))
        return true
    }

    fun enter(): Boolean {
        if (ui.replyTarget != null) return false
        if (editing != null) {
            val query = editing.orEmpty().trim()
            editing = null
            if (archived) { archiveQuery = query; index = 0 } else applyFilter(filter.copy(query = query))
            return true
        }
        when (pane) {
            HubPane.LIVE -> return expand(ui.currentNotice)
            HubPane.HISTORY -> if (retention == HubRetention.OFF) configureHistory()
                else records.getOrNull(index)?.let(::readRecord)
            HubPane.CLEAR, HubPane.DISABLE -> {
                if (pane == HubPane.DISABLE) chooseRetention(HubRetention.OFF) else {
                    history.clear()
                    openHistory()
                }
            }
            HubPane.DETAIL -> back()
            else -> choices.getOrNull(index)?.choose?.invoke()
        }
        return true
    }

    fun open(item: HubItem) {
        if (pane != HubPane.LIVE || item !in notices) return
        if (editing != null) {
            enter()
            ui.focusNotice(item)
        } else if (!expand(item)) ui.openNotice(item)
    }

    private fun expand(item: HubItem?): Boolean {
        if (item == null || expanded != null || groups.none { it.first == item && it.members.size > 1 }) return false
        expanded = item.thread
        ui.focusNotice(item)
        return true
    }

    fun menu() { target = ui.currentNotice; show(HubPane.TOOLS) }
    fun sources() = show(HubPane.SOURCES)
    fun search() { editing = if (archived) archiveQuery else filter.query }
    fun change(value: String) {
        if (editing == null) return
        if (value.length > 512) return ui.message("Запрос длиннее 512 знаков")
        editing = value
    }

    private fun applyFilter(next: HubFilter) {
        show(HubPane.LIVE)
        filter = next
        expanded = null
        ui.changeHubTab(ui.hubTab)
    }

    fun clearFilter() = applyFilter(HubFilter())

    fun togglePrivacy() {
        privateMode = !privateMode
        prefs.edit { putBoolean("masked", privateMode) }
        if (ui.page == Page.SEARCH) ui.universal.refresh()
        filter = filter.copy(query = "")
        archiveQuery = ""
        if (!archived) show(HubPane.LIVE)
    }

    private fun save(next: HubMarks) {
        if (maxOf(next.apps.size, next.threads.size, next.important.size) > 256)
            return ui.message("Лимит — 256 отметок")
        prefs.edit {
            putStringSet("apps", next.apps)
            putStringSet("threads", next.threads)
            putStringSet("important", next.important)
        }
        marks = next
    }

    private fun Set<String>.toggle(id: String) = if (id in this) this - id else this + id

    // Menus must not switch recipients if a notification is withdrawn or replaced under the same key.
    private fun withLive(item: HubItem, action: () -> Unit) {
        show(HubPane.LIVE)
        if (!ui.hub.connected || item !in notices) return ui.message("Уведомление изменилось")
        ui.focusNotice(item)
        action()
    }

    private fun tools(item: HubItem?) = buildList {
        if (item != null) {
            val app = item.source.id
            val thread = item.thread?.favoriteId
            add(HubChoice('I', if (marks.important(item)) "Снять отметку «Важное»" else "Отметить важным") {
                withLive(item) { save(marks.copy(important = marks.important.toggle(item.versionId))) }
            })
            if (thread != null) add(HubChoice('C', if (thread in marks.threads) "Убрать диалог из избранного" else "Диалог в избранное") {
                withLive(item) { save(marks.copy(threads = marks.threads.toggle(thread))) }
            })
            val verb = if (app in marks.apps) "Убрать из избранного" else "В избранное"
            add(HubChoice('A', "$verb · ${item.sourceLabel}") {
                withLive(item) { save(marks.copy(apps = marks.apps.toggle(app))) }
            })
            if (item.canReply && !privateMode) add(HubChoice('T', "Шаблоны ответа") { target = item; show(HubPane.TEMPLATES) })
            if (item.canDismiss) add(HubChoice('S', "Отложить на час") { withLive(item) { ui.dismiss(snooze = true) } })
        }
        add(HubChoice('V', "Только избранные" + check(filter.scope == HubScope.FAVORITES)) { scope(HubScope.FAVORITES) })
        add(HubChoice('B', "Только важные" + check(filter.scope == HubScope.IMPORTANT)) { scope(HubScope.IMPORTANT) })
        add(HubChoice('P', "Скрывать текст" + check(privateMode), ::togglePrivacy))
        add(HubChoice('H', "История · ${retention.label}", ::openHistory))
        if (filtered) add(HubChoice('X', "Сбросить фильтры", ::clearFilter))
    }

    private fun check(on: Boolean) = if (on) "  ✓" else ""
    private fun scope(value: HubScope) = applyFilter(filter.copy(scope = if (filter.scope == value) HubScope.ALL else value))

    val choices: List<HubChoice> get() = when (pane) {
        HubPane.TOOLS -> tools(target)
        HubPane.SOURCES -> buildList {
            add(HubChoice(null, "Все приложения" + check(filter.source == null)) { applyFilter(filter.copy(source = null)) })
            ui.hub.items.distinctBy { it.source }.sortedBy { it.sourceLabel }.forEach { item ->
                add(HubChoice(null, item.sourceLabel + check(filter.source == item.source)) {
                    applyFilter(filter.copy(source = item.source))
                })
            }
        }
        HubPane.TEMPLATES -> listOf("Да, спасибо!", "Сейчас занят, отвечу позже.", "Уже в пути.", "Перезвоню.").map { text ->
            HubChoice(null, text) {
                target?.let { item -> withLive(item) {
                    ui.startReply()
                    if (ui.replyTarget == item) ui.replyDraft = text
                } }
            }
        }
        HubPane.RETENTION -> HubRetention.entries.map { mode ->
            HubChoice(null, mode.label + check(retention == mode)) {
                if (mode == HubRetention.OFF && mode != retention) show(HubPane.DISABLE) else chooseRetention(mode)
            }
        }
        else -> emptyList()
    }

    fun openHistory() {
        show(HubPane.HISTORY)
        refreshHistory()
    }

    fun refreshHistory() {
        if (!archived) return
        val selected = records.getOrNull(index)?.id
        saved = if (ui.hub.connected) history.read() else emptyList()
        if (pane == HubPane.DETAIL && detail == null) pane = HubPane.HISTORY
        if (pane == HubPane.HISTORY) index = records.indexOfFirst { it.id == selected }.coerceAtLeast(0)
    }

    fun readRecord(record: HubRecord) {
        if (editing != null) enter()
        val position = records.indexOf(record)
        if (position < 0 || pane != HubPane.HISTORY) return
        index = position
        detailId = record.id
        pane = HubPane.DETAIL
    }

    fun askClear() { if (retention != HubRetention.OFF) show(HubPane.CLEAR) }

    fun configureHistory() {
        show(HubPane.RETENTION)
        index = retention.ordinal
    }

    private fun chooseRetention(mode: HubRetention) {
        if (mode != HubRetention.OFF && !ui.hub.connected) return ui.message("Сначала подключи Hub")
        history.select(mode)
        retention = history.retention
        archiveQuery = ""
        openHistory()
    }

    /** null = normal Launcher handling, false = the editor/system owns the event. */
    fun dispatch(event: KeyEvent): Boolean? {
        if (event.action != ACTION_DOWN || ui.replyTarget != null) return null
        val code = event.keyCode
        val enterKey = code == KEYCODE_ENTER || code == KEYCODE_NUMPAD_ENTER || code == KEYCODE_DPAD_CENTER
        if (editing != null) return if (enterKey) enter() else false
        val key = if (code in KEYCODE_A..KEYCODE_Z) 'A' + (code - KEYCODE_A) else null
        if (pane != HubPane.LIVE) {
            // In particular, never let R/D/S or Enter fall through to a live action from history.
            when {
                enterKey -> enter()
                code == KEYCODE_DPAD_DOWN || key == 'J' -> move(1)
                code == KEYCODE_DPAD_UP || key == 'K' -> move(-1)
                code == KEYCODE_SPACE -> ui.home()
                code == KEYCODE_DEL -> back()
                pane == HubPane.HISTORY && key == 'L' -> configureHistory()
                pane == HubPane.HISTORY && key == 'X' -> askClear()
                pane == HubPane.HISTORY && key == 'Q' && retention != HubRetention.OFF -> search()
                pane == HubPane.HISTORY && key == 'P' -> togglePrivacy()
                key != null -> choices.find { it.key == key }?.choose?.invoke()
                else -> return false
            }
            return true
        }
        if (code == KEYCODE_TAB || code == KEYCODE_DPAD_LEFT || code == KEYCODE_DPAD_RIGHT ||
            code == KEYCODE_MENU || code == KEYCODE_ALT_LEFT || code == KEYCODE_ALT_RIGHT ||
            key == 'F' || (enterKey && event.isShiftPressed)) {
            expanded = null
            return null
        }
        when {
            key == 'H' -> openHistory()
            key == 'P' -> togglePrivacy()
            !ui.hub.connected -> return null
            key == 'Q' || code == KEYCODE_SLASH -> search()
            key == 'O' -> menu()
            key == 'M' -> sources()
            key == 'R' || key == 'D' || key == 'S' -> {
                if (!expand(ui.currentNotice)) return null
                ui.message("Выбери уведомление")
            }
            key == 'T' && privateMode -> ui.message("Проверь получателя · P, чтобы показать текст")
            key != null -> {
                val action = tools(ui.currentNotice).find { it.key == key } ?: return null
                action.choose()
            }
            else -> return null
        }
        return true
    }
}
