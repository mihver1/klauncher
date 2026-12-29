package dev.klauncher

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import dev.klauncher.catalog.AppCatalog
import dev.klauncher.catalog.LaunchApp
import dev.klauncher.hub.HubItem
import dev.klauncher.hub.HubListener
import dev.klauncher.hub.HubState
import dev.klauncher.hub.HubStore
import dev.klauncher.update.UpdateState
import java.time.ZonedDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class Page {
    HOME, SEARCH, HUB, ACTIONS, PERSON, PICK_KEY, BINDINGS, PREFERENCES, CALENDAR, SHELF, ALARMS, BACKUP,
    LAYOUT, LIBRARY, POWER, VOICE, PROFILES, MACROS, TASKS,
}
internal enum class HubTab(val label: String) { ALL("Все"), PEOPLE("Люди"), OTHER("Прочее") }
internal enum class AppAction(val letter: Char, val title: String) {
    BIND('B', "Назначить клавишу"), PREFIX('C', "Создать команду"), INFO('I', "О приложении"),
    UNBIND('D', "Снять назначения"), OPEN('O', "Открыть"),
    ORGANIZE('L', "Организовать"),
}

/** Main-thread state shared by physical keys, touch and accessibility actions. */
internal class Launcher(
    private val activity: MainActivity,
    val weather: WeatherState = WeatherState(activity, activity.lifecycleScope),
    val updates: UpdateState = UpdateState(activity),
) {
    val prefs = Preferences(activity, this)
    val planner = CalendarPanel(activity, this)
    val contacts = ContactPanel(activity, this)
    val shelf = TextShelf(activity, this)
    val alarms = AlarmPanel(activity, this)
    val backup get() = activity.backup
    val voice = VoicePanel(activity)
    val sources = SearchSources(activity, this)
    val universal = UniversalSearch(activity, this)
    private data class SearchReturn(val text: String, val millis: Long?, val key: String)
    private var returnSearch by mutableStateOf<SearchReturn?>(null)
    val fromSearch get() = returnSearch != null
    private var voiceFromSearch = false
    var speechMillis by mutableStateOf<Long?>(null); private set
    val spoken get() = speechMillis != null
    private var spokenTool by mutableStateOf<ToolKind?>(null)
    private val catalog = AppCatalog(activity)
    private var indexing: Job? = null
    private var calendarQuery: Job? = null
    private var toast: Toast? = null
    private var index by mutableStateOf(SearchIndex())
    var allApps by mutableStateOf(emptyList<LaunchApp>()); private set
    private var shortcuts = emptyList<Entry.Shortcut>()
    val library = LibraryPanel(activity, this)
    val profiles = Profiles(activity, this)
    var layout by mutableStateOf(HomeLayout(activity, profiles.active)); private set
    val holds = HoldStore(activity, catalog, profiles.active)
    val commands = SearchCommands(activity, holds) { index }
    var ready by mutableStateOf(false); private set
    var page by mutableStateOf(Page.HOME); private set
    var dayClock: () -> ZonedDateTime = { ZonedDateTime.now() }
    var now by mutableStateOf(dayClock()); private set
    var agenda by mutableStateOf(Agenda()); private set
    var hub by mutableStateOf(HubState()); private set
    var hubAllowed by mutableStateOf(false); private set
    var query by mutableStateOf(""); private set
    var queryTooLong by mutableStateOf(false); private set
    var editingQuery by mutableStateOf(false)
    var searchTab by mutableStateOf(SearchTab.ALL); private set
    var hubTab by mutableStateOf(HubTab.ALL); private set
    val power = PowerPanel(this) { index }
    val macros = MacroPanel(activity, this) { index }
    val tasks by lazy { TaskPanel(activity, this) }
    var shifted by mutableStateOf(false); private set
    var assigning by mutableStateOf<Char?>(null); private set
    var contactAction by mutableStateOf<HoldKind?>(null); private set
    val slot get() = HoldSlot(assigning ?: selectedLetter, shifted)
    var replyTarget by mutableStateOf<HubItem?>(null); private set
    var replyDraft by mutableStateOf("")
    var cursor by mutableIntStateOf(0); private set
    var actionIndex by mutableIntStateOf(0); private set
    var keyIndex by mutableIntStateOf(0); private set
    private var selectedKey by mutableStateOf<String?>(null)
    private var actionApp by mutableStateOf<LaunchApp?>(null)
    val catalogRows by derivedStateOf {
        if (spoken) {
            // A custom URL/share alias must never capture dictated text, even after a correction.
            val kind = spokenTool
            return@derivedStateOf if (kind != null && query.startsWith("${kind.prefix} ") &&
                (searchTab == SearchTab.ALL || searchTab == SearchTab.ACTIONS)) {
                listOf(Entry.Tool(kind, query.substringAfter(' ').trim()))
            } else index.standard(query, searchTab)
        }
        val rows = index.find(query, searchTab, commands.rules)
        // Match names only, without intercepting explicit commands or their arguments.
        if (assigning == null && (searchTab == SearchTab.ALL || searchTab == SearchTab.ACTIONS) &&
            query.isNotBlank() && !query.trimStart().startsWith('?') &&
            rows.none { it is Entry.Quick || it is Entry.Answer || it is Entry.Tool || it is Entry.Direct ||
                it is Entry.TaskCommand }) {
            return@derivedStateOf rows + macros.matches(query)
        }
        val tool = rows.firstOrNull() as? Entry.Tool
        if (tool == null || tool.argument.isEmpty() || tool.kind.timed) rows
        else rows + shelf.matches(tool.kind, tool.argument).map { Entry.Tool(tool.kind, tool.argument, it) }
    }
    val results by derivedStateOf {
        val people = contacts.rows
        when {
            queryTooLong -> emptyList()
            searchTab == SearchTab.PEOPLE -> people
            searchTab != SearchTab.ALL -> catalogRows
            universal.filesOnly -> universal.rows
            else -> mergeSearchResults(catalogRows, people, universal.rows)
        }
    }
    val hubTools = HubTools(activity, this)
    val notices get() = hubTools.notices
    val currentNotice get() = notices.firstOrNull { it.key == selectedKey } ?: notices.firstOrNull()
    val selectedApp get() = actionApp
    val selectedLetter get() = 'A' + keyIndex

    fun message(text: String) {
        toast?.cancel()
        toast = Toast.makeText(activity, text, Toast.LENGTH_SHORT).also { it.show() }
    }

    fun refreshApps() {
        indexing?.cancel()
        indexing = activity.lifecycleScope.launch {
            val apps = catalog.load()
            shortcuts = activity.loadShortcuts(apps)
            allApps = apps
            libraryChanged()
            ready = true
        }
    }

    fun libraryChanged() {
        val focus = results.getOrNull(cursor)?.takeIf { it is Entry.Person || it is Entry.Local || cursor != 0 }
        val visible = library.visible(allApps)
        val parents = visible.associateBy { it.id }
        val available = shortcuts.mapNotNull { row ->
            parents[row.parent.id]?.let { Entry.Shortcut(row.shortcut, it) }
        }
        index = SearchIndex(visible, available)
        reselect(focus?.index?.id)
    }

    // While typing the best match stays first. Preserve an explicit selection when slower sources arrive.
    val searchFocus get() = if (editingQuery && cursor == 0) null else results.getOrNull(cursor)?.index?.id

    fun reselect(id: String?) {
        cursor = if (id == null) 0 else results.indexOfFirst { it.index.id == id }.coerceAtLeast(0)
    }

    fun refreshDay(at: ZonedDateTime = dayClock()) {
        now = at
        calendarQuery?.cancel()
        if (layout.enabled(HomeBlock.CALENDAR)) {
            calendarQuery = activity.lifecycleScope.launch { agenda = activity.readAgenda(at, prefs.selected) }
        } else agenda = Agenda(allowed = activity.calendarGranted())
        prefs.refreshSources()
        if (page == Page.CALENDAR) planner.refresh()
        if (page == Page.SEARCH) universal.refresh()
    }

    fun refreshPermissions() {
        contacts.refresh()
        hubAllowed = HubStore.accessGranted(activity)
        if (!hubAllowed) updateHub(HubState())
        if (agenda.allowed != activity.calendarGranted()) refreshDay()
    }

    fun updateHub(state: HubState) {
        val wasConnected = hub.connected
        hub = state
        if (state.connected) hubAllowed = true
        hubTools.changed()
        if (wasConnected != state.connected && page == Page.SEARCH) universal.refresh()
        if (page == Page.HUB) selectedKey = currentNotice?.key
        if (!state.connected) stopReply()
    }

    fun home() {
        universal.clear()
        returnSearch = null
        if (page == Page.PREFERENCES) prefs.close()
        if (page == Page.CALENDAR) planner.close()
        if (page == Page.SHELF) shelf.close()
        if (page == Page.ALARMS) alarms.close()
        if (page == Page.BACKUP) backup.close()
        if (page == Page.VOICE) voice.close()
        if (page == Page.PROFILES) profiles.menu.close()
        if (page == Page.MACROS) macros.close()
        if (page == Page.TASKS) tasks.close()
        speechMillis = null
        spokenTool = null
        if (page == Page.LIBRARY) library.close()
        if (page == Page.POWER) power.close()
        if (page == Page.LAYOUT) {
            refreshDay()
            if (layout.enabled(HomeBlock.WEATHER)) weather.refresh() else weather.stop()
        }
        hubTools.reset()
        contacts.clear()
        stopReply()
        assigning = null
        shifted = false
        contactAction = null
        actionApp = null
        page = Page.HOME
        cursor = 0
        query = ""
        queryTooLong = false
        editingQuery = false
        searchTab = SearchTab.ALL
    }

    fun showTasks(tab: TaskTab = TaskTab.ALL, id: java.util.UUID? = null) {
        home()
        page = Page.TASKS
        tasks.open(tab, id)
    }

    fun showMacros(slot: HoldSlot? = null) {
        home()
        page = Page.MACROS
        macros.open(slot)
    }

    fun showProfiles() {
        home()
        page = Page.PROFILES
        profiles.menu.open()
    }

    fun applyProfile() {
        holds.activate(profiles.active)
        layout = HomeLayout(activity, profiles.active)
        refreshDay()
        if (layout.enabled(HomeBlock.WEATHER)) weather.refresh() else weather.stop()
    }

    fun showPreferences(section: Section = Section.ROOT) {
        home()
        page = Page.PREFERENCES
        prefs.open(section)
    }

    fun showBackup() {
        home()
        page = Page.BACKUP
        backup.open()
    }

    fun showLayout() {
        home()
        layout.open()
        page = Page.LAYOUT
    }

    fun showLibrary(app: LaunchApp? = null) {
        home()
        library.open(app)
        page = Page.LIBRARY
    }

    fun openTool(kind: ToolKind, filter: String = "", saved: SavedText? = null) {
        home()
        if (kind.timed) {
            page = Page.ALARMS
            alarms.open(kind)
        } else {
            page = Page.SHELF
            shelf.open(kind, filter, saved)
        }
    }

    private fun useTool(entry: Entry.Tool) {
        if (page != Page.SEARCH || queryTooLong || entry !in results) return
        when {
            entry.argument.isEmpty() -> openTool(entry.kind)
            entry.saved != null || entry.kind == ToolKind.CLIP -> openTool(entry.kind, entry.argument, entry.saved)
            entry.kind == ToolKind.NOTE -> shelf.addNote(entry.argument)
            else -> {
                val parsed = entry.parseTime(dayClock()) ?: return message("Пример: ${entry.kind.example}")
                val input = query
                openTool(entry.kind)
                alarms.prepare(input, parsed)
            }
        }
    }

    fun showHub() {
        home()
        hubTab = profiles.inbox.tab
        hubTools.openInbox(profiles.inbox)
        selectedKey = notices.firstOrNull()?.key
        page = Page.HUB
    }

    private fun browse() {
        home()
        page = Page.SEARCH
    }

    fun search() {
        browse()
        editingQuery = true
    }

    fun showVoice(hold: Boolean = false) {
        if (page == Page.VOICE || assigning != null) return
        voiceFromSearch = page == Page.SEARCH
        if (!voiceFromSearch) home()
        universal.clear()
        contacts.clear()
        editingQuery = false
        page = Page.VOICE
        if (hold) activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        voice.open(hold)
    }

    fun leaveVoice() {
        if (!voiceFromSearch) return home()
        voice.close()
        page = Page.SEARCH
        universal.search()
        contacts.search()
    }

    fun downloadVoiceModel() {
        start(Intent(Intent.ACTION_VIEW, VoiceModel.DOWNLOAD.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    fun previewSpeech(text: String, millis: Long) {
        if (page != Page.VOICE || text.isBlank()) return
        val preview = spokenQuery(text)
        // Open in browse mode. No automatic action or IME handoff until the user selects or edits.
        browse()
        speechMillis = millis
        spokenTool = preview.tool
        searchTab = preview.tab
        changeQuery(preview.query)
    }

    fun type(ch: Char) {
        if (page == Page.HOME) search()
        if (page != Page.SEARCH || ch.isISOControl()) return
        editingQuery = true
        changeQuery(query + ch)
    }

    fun changeQuery(value: String, focus: String? = null) {
        // An oversized paste must never leave an older action armed under Enter.
        queryTooLong = value.length > 512
        if (queryTooLong) {
            universal.clear()
            contacts.clear()
            return message("Запрос длиннее 512 знаков")
        }
        if (value.isEmpty()) {
            speechMillis = null
            spokenTool = null
        }
        // Never silently join parts of a multiline paste into a new URL or address.
        query = value.map { if (it.isISOControl()) ' ' else it }.joinToString("")
        cursor = 0
        universal.search(focus)
        contacts.search()
    }

    fun clearContacts() {
        if (page == Page.PERSON) back()
        contacts.clear()
        if (page == Page.SEARCH) cursor = 0
    }

    fun hold(key: Char, shift: Boolean = false) {
        if (page != Page.HOME) return
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val slot = HoldSlot(key, shift)
        val action = holds[slot]
        when {
            !ready && (action == null || action.needsCatalog) -> message("Читаю список приложений…")
            action == null -> chooseKey(key, shift)
            else -> power.run(action)
        }
    }

    fun move(delta: Int): Boolean {
        if (replyTarget != null) return false
        fun step(from: Int, count: Int) = (from + delta).mod(count.coerceAtLeast(1))
        when (page) {
            Page.HOME -> if (delta > 0) browse() else showHub()
            Page.SEARCH -> {
                editingQuery = false
                universal.moved()
                cursor = step(cursor, results.size)
            }
            Page.HUB -> {
                if (hubTools.move(delta)) return true
                val i = notices.indexOfFirst { it.key == selectedKey }.coerceAtLeast(0)
                selectedKey = notices.getOrNull(step(i, notices.size))?.key
            }
            Page.ACTIONS -> actionIndex = step(actionIndex, AppAction.entries.size)
            Page.PERSON -> contacts.move(delta)
            Page.SHELF -> return shelf.move(delta)
            Page.ALARMS -> alarms.move(delta)
            Page.BACKUP -> return backup.move(delta)
            Page.VOICE -> return voice.move(delta)
            Page.POWER -> return power.move(delta)
            Page.PROFILES -> return profiles.menu.move(delta)
            Page.MACROS -> return macros.move(delta)
            Page.TASKS -> return tasks.move(delta)
            Page.LAYOUT -> return layout.move(delta)
            Page.LIBRARY -> return library.move(delta)
            Page.PICK_KEY, Page.BINDINGS -> keyIndex = step(keyIndex, 26)
            Page.PREFERENCES -> prefs.move(delta)
            Page.CALENDAR -> return planner.move(delta)
        }
        return true
    }

    fun tab(delta: Int) {
        when (page) {
            Page.SEARCH -> {
                editingQuery = false
                changeSearchTab(SearchTab.entries[(searchTab.ordinal + delta).mod(SearchTab.entries.size)])
            }
            Page.HUB -> changeHubTab(HubTab.entries[(hubTab.ordinal + delta).mod(HubTab.entries.size)])
            Page.PICK_KEY, Page.BINDINGS -> shifted = !shifted
            Page.MACROS -> macros.tab(delta)
            Page.TASKS -> tasks.tab(delta)
            Page.LIBRARY -> library.tab(delta)
            Page.CALENDAR -> planner.changeDay(delta)
            else -> move(delta)
        }
    }

    fun changeSearchTab(value: SearchTab) {
        if (assigning == null) searchTab = value
        cursor = 0
        universal.search()
        contacts.search()
    }

    fun changeHubTab(value: HubTab) {
        hubTab = value
        selectedKey = notices.firstOrNull()?.key
    }

    fun enter() {
        when (page) {
            Page.HOME -> search()
            Page.SEARCH -> if (queryTooLong) message("Сократи запрос до 512 знаков")
                else if (searchTab == SearchTab.PEOPLE && !contacts.allowed) contacts.request()
                else if (universal.filesOnly && sources.folder == null) showPreferences(Section.SOURCES)
                else results.getOrNull(cursor)?.let { select(it) }
            Page.ACTIONS -> runAction(AppAction.entries[actionIndex])
            Page.PERSON -> contacts.run()
            Page.SHELF -> shelf.enter()
            Page.ALARMS -> alarms.enter()
            Page.BACKUP -> backup.enter()
            Page.VOICE -> voice.enter()
            Page.LAYOUT -> layout.enter()
            Page.LIBRARY -> library.enter()
            Page.POWER -> power.enter()
            Page.PROFILES -> profiles.menu.enter()
            Page.MACROS -> macros.enter()
            Page.TASKS -> tasks.enter()
            Page.HUB -> when {
                replyTarget != null -> sendReply()
                hubTools.enter() -> Unit
                !hubAllowed || !hub.connected -> notificationSettings()
                else -> currentNotice?.let { openNotice(it) }
            }
            Page.PICK_KEY, Page.BINDINGS -> chooseKey(selectedLetter)
            Page.PREFERENCES -> prefs.enter()
            Page.CALENDAR -> planner.enter()
        }
    }

    fun delete() {
        when {
            page == Page.SEARCH && query.isNotEmpty() -> changeQuery(query.dropLast(1))
            page == Page.SHELF -> shelf.delete()
            page == Page.ALARMS -> alarms.askCancel()
            page == Page.BINDINGS -> bind(null)
            page == Page.POWER && power.section == HoldKind.PROFILE && holds[slot]?.kind == HoldKind.PROFILE -> bind(null)
            else -> back()
        }
    }

    fun back() {
        when {
            replyTarget != null -> stopReply()
            page == Page.PREFERENCES -> prefs.back()
            page == Page.CALENDAR -> planner.back()
            page == Page.SHELF -> shelf.back()
            page == Page.ALARMS -> alarms.back()
            page == Page.BACKUP -> backup.back()
            page == Page.VOICE -> voice.back()
            page == Page.PROFILES -> profiles.menu.back()
            page == Page.MACROS -> macros.back()
            page == Page.TASKS -> tasks.back()
            page == Page.HUB && hubTools.back() -> Unit
            page == Page.LIBRARY && library.back() -> Unit
            page == Page.LAYOUT && layout.picking -> layout.key('P')
            page == Page.POWER -> if (!power.back()) chooseKey(slot.letter)
            page == Page.SEARCH && contactAction != null -> showPower()
            page == Page.PICK_KEY -> page = Page.ACTIONS
            page == Page.PERSON -> { contacts.close(); page = Page.SEARCH }
            page == Page.ACTIONS -> page = Page.SEARCH
            else -> home()
        }
    }

    fun select(entry: Entry) {
        if (assigning != null) {
            if (page != Page.SEARCH || queryTooLong || entry !in results) return
            val kind = contactAction
            when {
                entry is Entry.Person && kind != null && contacts.open(entry.hit) ->
                    bind(HoldAction(kind, entry.hit.reference()))
                entry is Entry.App && kind == null -> bind(HoldAction(HoldKind.APP, entry.app.id))
            }
            return
        }
        when (entry) {
            is Entry.Local -> openLocal(entry)
            is Entry.TaskCommand -> if (page == Page.SEARCH && !queryTooLong && entry in results) {
                if (entry.argument.isEmpty()) showTasks(entry.tab) else tasks.capture(entry.argument)
            }
            is Entry.Sequence -> if (page == Page.SEARCH && entry in results) {
                showMacros()
                macros.review(entry.id)
            }
            is Entry.Tool -> useTool(entry)
            is Entry.Answer -> copyText(entry.answer.value)
            is Entry.Direct -> {
                val value = entry.target.value
                openExternal(when (entry.target.kind) {
                    TargetKind.WEB -> Intent(Intent.ACTION_VIEW, value.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
                    TargetKind.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", value, null))
                    TargetKind.PHONE -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null))
                })
            }
            is Entry.Person -> if (contacts.open(entry.hit)) {
                editingQuery = false
                page = Page.PERSON
            }
            is Entry.Quick -> runCommand(entry.invocation)
            is Entry.App -> launch(entry.app)
            is Entry.Action -> when (entry.command) {
                Command.HUB -> showHub()
                Command.NEW_EVENT -> newEvent()
                Command.LAYOUT -> showLayout()
                Command.LIBRARY -> showLibrary()
                Command.CALENDAR -> calendar()
                Command.BINDINGS -> showKeys()
                Command.PREFERENCES -> showPreferences()
                Command.ACCENT -> showPreferences(Section.ACCENT)
                Command.WEATHER -> showPreferences(Section.WEATHER)
                Command.CALENDARS -> showPreferences(Section.CALENDARS)
                Command.DEFAULT_HOME -> homeSettings()
                Command.NOTIFICATIONS -> notificationSettings()
                Command.SETTINGS -> start(Intent(Settings.ACTION_SETTINGS))
                Command.DETAILS -> launcherDetails()
                Command.COMMANDS -> showPreferences(Section.COMMANDS)
                Command.UPDATES -> showPreferences(Section.UPDATES)
                Command.CONTACTS -> { search(); changeSearchTab(SearchTab.PEOPLE) }
                Command.NOTES, Command.SNIPPETS, Command.TIMERS, Command.REMINDERS ->
                    openTool(ToolKind.entries.first { it.command == entry.command })
                Command.BACKUP -> showBackup()
                Command.VOICE -> showVoice()
                Command.SOURCES -> showPreferences(Section.SOURCES)
                Command.PROFILES -> showProfiles()
                Command.MACROS -> showMacros()
                Command.TASKS -> showTasks()
                Command.WIFI -> start(Intent(Settings.ACTION_WIFI_SETTINGS))
                Command.BLUETOOTH -> start(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            is Entry.Shortcut -> {
                try {
                    val host = activity.getSystemService(LauncherApps::class.java) ?: return
                    host.startShortcut(entry.shortcut, null, null)
                    library.launched(entry.parent)
                    home()
                } catch (_: RuntimeException) {
                    message("Ярлык недоступен")
                    refreshApps()
                }
            }
        }
    }

    private fun openLocal(row: Entry.Local) {
        if (page != Page.SEARCH || row !in results) return
        val bookmark = SearchReturn(query, speechMillis, row.index.id)
        when (val hit = row.hit) {
            is LocalHit.Task -> {
                if (!sources.tasks || tasks.store.items.none { it.id == hit.id }) return universal.refresh()
                showTasks(id = hit.id)
            }
            is LocalHit.Note -> {
                val note = shelf.matches(ToolKind.NOTE, "").find { it.id == hit.item.id }
                    ?: return universal.refresh()
                openTool(ToolKind.NOTE, saved = note)
            }
            is LocalHit.Event -> {
                if (!activity.calendarGranted() || prefs.selected?.contains(hit.meeting.calendarId) == false) {
                    return universal.refresh()
                }
                calendar(hit.meeting)
            }
            is LocalHit.Reminder -> {
                openTool(ToolKind.REMINDER)
                if (!alarms.focus(hit.item.id)) {
                    returnSearch = bookmark
                    backToSearch()
                    return message("Напоминание уже недоступно")
                }
            }
            is LocalHit.History -> {
                if (!sources.history) return universal.refresh()
                showHub()
                hubTools.openHistory()
                hubTools.readRecord(hit.record)
            }
            is LocalHit.Document -> return universal.view(row, hit.file)
        }
        returnSearch = bookmark
        if (page == Page.HUB && hubTools.pane != HubPane.DETAIL) {
            backToSearch()
            message("Запись уже недоступна")
        }
    }

    fun backToSearch(): Boolean {
        val previous = returnSearch ?: return false
        browse()
        speechMillis = previous.millis
        changeQuery(previous.text, previous.key)
        return true
    }

    fun viewDocument(intent: Intent) {
        if (page == Page.SEARCH) start(intent)
    }

    fun editCommand(rule: QuickRule) {
        showPreferences(Section.COMMANDS)
        commands.edit(rule)
    }

    fun addCommand(entry: Entry) {
        if (assigning != null || index.target(entry.index.id) == null) return
        showPreferences(Section.COMMANDS)
        commands.edit()
        commands.update(QuickRule(title = entry.title.take(60), target = entry.index.id))
    }

    fun runCommand(hit: Invocation) {
        val rule = hit.rule
        if (!hit.ready) {
            if (page != Page.SEARCH) search()
            editingQuery = true
            changeQuery("${rule.prefix} ")
            return
        }
        val intent = when (rule.target) {
            QuickRule.WEB -> {
                val link = rule.link(hit.text) ?: return message("Проверь ссылку команды")
                Intent(Intent.ACTION_VIEW, link.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
            }
            QuickRule.SHARE -> Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, hit.text), null,
            )
            QuickRule.DIAL -> {
                val number = hit.text.filterNot { it.isWhitespace() || it in "()-" }
                if (!Regex("""[+]?[0-9]{1,32}""").matches(number)) return message("Проверь номер телефона")
                Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
            }
            else -> {
                // Resolve against the live catalog so stale aliases cannot start a different activity.
                val target = index.target(rule.target) ?: return message("Действие недоступно. Измени команду через Alt.")
                select(target)
                return
            }
        }
        openExternal(intent)
    }

    fun openExternal(intent: Intent): Boolean {
        if (!start(intent)) return false
        home()
        return true
    }

    fun copyText(value: String) {
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
            ?: return message("Буфер обмена недоступен")
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("KLauncher", value))
            if (Build.VERSION.SDK_INT < 33) message("Скопировано")
            home()
        } catch (_: SecurityException) {
            message("Нет доступа к буферу обмена")
        }
    }

    fun canLaunch(app: LaunchApp) = index.target(app.id) is Entry.App && catalog.available(app)

    fun launch(app: LaunchApp): Boolean {
        if (allApps.any { it.id == app.id } && catalog.launch(activity, app)) {
            library.launched(app)
            home()
            return true
        }
        message("Не удалось открыть ${app.label}")
        refreshApps()
        return false
    }

    fun actions() {
        if (page == Page.SEARCH && assigning != null) return showPower()
        when (page) {
            Page.HOME -> showKeys()
            Page.SEARCH -> when (val entry = results.getOrNull(cursor)) {
                is Entry.App -> actionsFor(entry.app)
                is Entry.Quick -> editCommand(entry.invocation.rule)
                is Entry.TaskCommand -> showTasks(entry.tab)
                is Entry.Tool -> openTool(entry.kind, if (entry.kind.timed) "" else entry.argument)
                is Entry.Direct -> copyText(entry.target.value)
                is Entry.Local -> showPreferences(Section.SOURCES)
                is Entry.Sequence -> select(entry)
                is Entry.Person -> select(entry)
                is Entry.Answer -> Unit
                null -> changeSearchTab(SearchTab.ACTIONS)
                else -> addCommand(entry)
            }
            Page.ACTIONS, Page.PERSON, Page.BINDINGS, Page.PICK_KEY -> back()
            Page.SHELF -> shelf.actions()
            Page.TASKS -> tasks.back()
            Page.ALARMS, Page.BACKUP, Page.LAYOUT, Page.LIBRARY, Page.POWER, Page.VOICE, Page.PROFILES, Page.MACROS -> back()
            Page.PREFERENCES -> if (commands.draft != null) commands.chooseTarget() else back()
            Page.CALENDAR -> planner.edit()
            Page.HUB -> changeHubTab(HubTab.ALL)
        }
    }

    fun actionsFor(app: LaunchApp) {
        if (assigning != null) return
        editingQuery = false
        actionApp = app
        actionIndex = 0
        page = Page.ACTIONS
    }

    fun runAction(choice: AppAction) {
        when (choice) {
            AppAction.BIND -> pickKey()
            AppAction.PREFIX -> actionApp?.let { addCommand(Entry.App(it)) }
            AppAction.INFO -> appDetails()
            AppAction.UNBIND -> clearAppKeys()
            AppAction.OPEN -> actionApp?.let { launch(it) }
            AppAction.ORGANIZE -> actionApp?.let { showLibrary(it) }
        }
    }

    fun appDetails() {
        val app = actionApp ?: return
        if (!catalog.details(activity, app)) message("Сведения о приложении недоступны")
    }

    private fun details(name: String) {
        start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", name, null)))
    }

    fun bound(letter: Char, shift: Boolean = false): LaunchApp? {
        val action = holds[HoldSlot(letter, shift)] ?: return null
        return (index.target(action.value) as? Entry.App)?.app?.takeIf { action.kind == HoldKind.APP }
    }

    fun bind(action: HoldAction?) {
        if (assigning == null && page != Page.PICK_KEY && page != Page.BINDINGS) return
        val shared = holds[slot]?.kind == HoldKind.PROFILE
        if (shared && action != null && action.kind != HoldKind.PROFILE) {
            return message("Клавиша общая. Сначала сними переключатель: Alt → выбери строку → Del")
        }
        holds.save(slot, action)
        val label = power.label(holds[slot]) ?: "Свободно"
        message(if (shared && action == null) "${slot.title} · Снято во всех профилях · $label" else "${slot.title} · $label")
        if (page != Page.BINDINGS) home()
    }

    fun clearAppKeys() {
        val app = actionApp ?: return
        holds.clearApp(app.id)
        page = Page.SEARCH
    }

    fun showKeys() {
        home()
        keyIndex = 0
        page = Page.BINDINGS
    }

    fun pickKey() {
        keyIndex = 0
        shifted = false
        page = Page.PICK_KEY
    }

    fun chooseKey(letter: Char, shift: Boolean = shifted) {
        val app = actionApp
        keyIndex = letter - 'A'
        if (page == Page.PICK_KEY && app != null) {
            shifted = shift
            bind(HoldAction(HoldKind.APP, app.id))
        } else {
            browse()
            assigning = letter
            shifted = shift
            searchTab = SearchTab.APPS
        }
    }

    fun showPower() {
        if (assigning == null) return
        editingQuery = false
        contactAction = null
        contacts.clear()
        power.close()
        page = Page.POWER
    }

    fun pickContact(kind: HoldKind) {
        val selected = slot
        search()
        assigning = selected.letter
        shifted = selected.shift
        contactAction = kind
        searchTab = SearchTab.PEOPLE
    }

    fun newEvent() {
        home()
        page = Page.CALENDAR
        planner.open(null)
        planner.create()
    }

    fun calendar(meeting: Meeting? = null) {
        if (!activity.calendarGranted()) {
            activity.askCalendar()
            return
        }
        home()
        page = Page.CALENDAR
        planner.open(meeting)
    }

    fun launcherDetails() = details(activity.packageName)

    fun openDav() {
        val app = activity.packageManager.getLaunchIntentForPackage("at.bitfire.davdroid")
        val website = Intent(Intent.ACTION_VIEW, "https://www.davx5.com/".toUri())
        if (app != null) start(app, website) else start(website)
    }

    fun syncSettings() = start(Intent(Settings.ACTION_SYNC_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    fun weatherSource() = start(Intent(Intent.ACTION_VIEW, "https://open-meteo.com/".toUri()))

    fun releases() {
        start(Intent(Intent.ACTION_VIEW, "https://github.com/mihver1/klauncher/releases/latest".toUri()))
    }

    fun homeSettings() = start(
        Intent(Settings.ACTION_HOME_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
    )

    fun notificationSettings() {
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val component = ComponentName(activity, HubListener::class.java)
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
            start(detail, list)
        } else {
            start(list)
        }
    }

    private fun start(vararg candidates: Intent): Boolean {
        for (intent in candidates) {
            try {
                activity.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Some firmware only exposes the parent settings screen.
            } catch (_: SecurityException) {
                // The OEM might not export a specific settings activity.
            }
        }
        message("На этом устройстве действие недоступно")
        return false
    }

    fun focusNotice(item: HubItem) { selectedKey = item.key }

    fun openNotice(item: HubItem) {
        if (HubStore.open(activity, item.key)) home() else message("Уведомление не открывается")
    }

    fun startReply() {
        val item = currentNotice ?: return
        if (hubTools.privateMode) return message("Нажми P, чтобы проверить получателя перед ответом")
        if (item.canReply) replyTarget = item else message("Быстрый ответ недоступен")
    }

    fun stopReply() {
        replyTarget = null
        replyDraft = ""
    }

    fun sendReply() {
        val recipient = replyTarget ?: return
        if (replyDraft.isBlank()) return
        if (recipient in hub.items && !hubTools.privateMode && HubStore.reply(activity, recipient, replyDraft.trim())) {
            stopReply()
        } else {
            message("Не удалось отправить: проверь уведомление")
        }
    }

    fun dismiss(snooze: Boolean = false) {
        val item = currentNotice ?: return
        val ok = if (snooze) HubStore.snooze(item.key) else HubStore.dismiss(item.key)
        if (!ok) message("Уведомление нельзя убрать")
    }
}
