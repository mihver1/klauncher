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
}
internal enum class HubTab(val label: String) { ALL("Все"), PEOPLE("Люди"), OTHER("Прочее") }
internal enum class AppAction(val letter: Char, val title: String) {
    BIND('B', "Назначить клавишу"), PREFIX('C', "Создать команду"), INFO('I', "О приложении"),
    UNBIND('D', "Снять назначения"), OPEN('O', "Открыть"),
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
    private val catalog = AppCatalog(activity)
    private var indexing: Job? = null
    private var calendarQuery: Job? = null
    private var toast: Toast? = null
    private var index by mutableStateOf(SearchIndex())
    val commands = SearchCommands(activity) { index }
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
    var bindings by mutableStateOf(catalog.bindings()); private set
    var assigning by mutableStateOf<Char?>(null); private set
    var replyTarget by mutableStateOf<HubItem?>(null); private set
    var replyDraft by mutableStateOf("")
    var cursor by mutableIntStateOf(0); private set
    var actionIndex by mutableIntStateOf(0); private set
    var keyIndex by mutableIntStateOf(0); private set
    private var selectedKey by mutableStateOf<String?>(null)
    private var actionApp by mutableStateOf<LaunchApp?>(null)
    private val catalogRows by derivedStateOf {
        val rows = index.find(query, searchTab, commands.rules)
        val tool = rows.firstOrNull() as? Entry.Tool
        if (tool == null || tool.argument.isEmpty() || tool.kind.timed) rows
        else rows + shelf.matches(tool.kind, tool.argument).map { Entry.Tool(tool.kind, tool.argument, it) }
    }
    val results by derivedStateOf {
        val people = contacts.rows
        when {
            queryTooLong -> emptyList()
            searchTab == SearchTab.PEOPLE -> people
            searchTab != SearchTab.ALL || people.isEmpty() -> catalogRows
            // Keep the usual first app or dial action under Enter when asynchronous results arrive.
            else -> catalogRows.take(1) + people + catalogRows.drop(1)
        }
    }
    val notices by derivedStateOf {
        hub.items.filter { hubTab == HubTab.ALL || it.isPerson == (hubTab == HubTab.PEOPLE) }
    }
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
            val next = SearchIndex(apps, activity.loadShortcuts(apps))
            val focus = results.getOrNull(cursor)?.takeIf { it is Entry.Person || cursor != 0 }
            index = next
            ready = true
            reselect(focus?.index?.id)
        }
    }

    fun reselect(id: String?) {
        cursor = if (id == null) 0 else results.indexOfFirst { it.index.id == id }.coerceAtLeast(0)
    }

    fun refreshDay(at: ZonedDateTime = dayClock()) {
        now = at
        calendarQuery?.cancel()
        calendarQuery = activity.lifecycleScope.launch { agenda = activity.readAgenda(at, prefs.selected) }
        prefs.refreshSources()
        if (page == Page.CALENDAR) planner.refresh()
    }

    fun refreshPermissions() {
        contacts.refresh()
        hubAllowed = HubStore.accessGranted(activity)
        if (!hubAllowed) updateHub(HubState())
        if (agenda.allowed != activity.calendarGranted()) refreshDay()
    }

    fun updateHub(state: HubState) {
        hub = state
        if (state.connected) hubAllowed = true
        if (page == Page.HUB) selectedKey = currentNotice?.key
        if (!state.connected) stopReply()
    }

    fun home() {
        if (page == Page.PREFERENCES) prefs.close()
        if (page == Page.CALENDAR) planner.close()
        if (page == Page.SHELF) shelf.close()
        if (page == Page.ALARMS) alarms.close()
        if (page == Page.BACKUP) backup.close()
        contacts.clear()
        stopReply()
        assigning = null
        actionApp = null
        page = Page.HOME
        cursor = 0
        query = ""
        queryTooLong = false
        editingQuery = false
        searchTab = SearchTab.ALL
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
        hubTab = HubTab.ALL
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

    fun type(ch: Char) {
        if (page == Page.HOME) search()
        if (page != Page.SEARCH || ch.isISOControl()) return
        editingQuery = true
        changeQuery(query + ch)
    }

    fun changeQuery(value: String) {
        // An oversized paste must never leave an older action armed under Enter.
        queryTooLong = value.length > 512
        if (queryTooLong) {
            contacts.clear()
            return message("Запрос длиннее 512 знаков")
        }
        // Never silently join parts of a multiline paste into a new URL or address.
        query = value.map { if (it.isISOControl()) ' ' else it }.joinToString("")
        cursor = 0
        contacts.search()
    }

    fun clearContacts() {
        if (page == Page.PERSON) back()
        contacts.clear()
        if (page == Page.SEARCH) cursor = 0
    }

    fun hold(key: Char) {
        if (page != Page.HOME) return
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val app = bound(key)
        if (app != null) launch(app) else if (ready) chooseKey(key) else message("Читаю список приложений…")
    }

    fun move(delta: Int): Boolean {
        if (replyTarget != null) return false
        fun step(from: Int, count: Int) = (from + delta).mod(count.coerceAtLeast(1))
        when (page) {
            Page.HOME -> if (delta > 0) browse() else showHub()
            Page.SEARCH -> {
                editingQuery = false
                cursor = step(cursor, results.size)
            }
            Page.HUB -> {
                val i = notices.indexOfFirst { it.key == selectedKey }.coerceAtLeast(0)
                selectedKey = notices.getOrNull(step(i, notices.size))?.key
            }
            Page.ACTIONS -> actionIndex = step(actionIndex, AppAction.entries.size)
            Page.PERSON -> contacts.move(delta)
            Page.SHELF -> return shelf.move(delta)
            Page.ALARMS -> alarms.move(delta)
            Page.BACKUP -> return backup.move(delta)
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
            Page.CALENDAR -> planner.changeDay(delta)
            else -> move(delta)
        }
    }

    fun changeSearchTab(value: SearchTab) {
        if (assigning == null) searchTab = value
        cursor = 0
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
                else results.getOrNull(cursor)?.let { select(it) }
            Page.ACTIONS -> runAction(AppAction.entries[actionIndex])
            Page.PERSON -> contacts.run()
            Page.SHELF -> shelf.enter()
            Page.ALARMS -> alarms.enter()
            Page.BACKUP -> backup.enter()
            Page.HUB -> when {
                replyTarget != null -> sendReply()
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
            page == Page.BINDINGS -> bind(selectedLetter, null)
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
            page == Page.PICK_KEY -> page = Page.ACTIONS
            page == Page.PERSON -> { contacts.close(); page = Page.SEARCH }
            page == Page.ACTIONS -> page = Page.SEARCH
            else -> home()
        }
    }

    fun select(entry: Entry) {
        when (entry) {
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
            is Entry.App -> {
                val key = assigning
                if (key != null) {
                    bind(key, entry.app)
                    home()
                } else launch(entry.app)
            }
            is Entry.Action -> when (entry.command) {
                Command.HUB -> showHub()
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
                Command.WIFI -> start(Intent(Settings.ACTION_WIFI_SETTINGS))
                Command.BLUETOOTH -> start(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            is Entry.Shortcut -> {
                try {
                    val host = activity.getSystemService(LauncherApps::class.java) ?: return
                    host.startShortcut(entry.shortcut, null, null)
                    home()
                } catch (_: RuntimeException) {
                    message("Ярлык недоступен")
                    refreshApps()
                }
            }
        }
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

    private fun runCommand(hit: Invocation) {
        val rule = hit.rule
        if (!hit.ready) {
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

    fun openExternal(intent: Intent) {
        if (start(intent)) home()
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

    private fun launch(app: LaunchApp) {
        if (catalog.launch(activity, app)) home() else {
            message("Не удалось открыть ${app.label}")
            refreshApps()
        }
    }

    fun actions() {
        when (page) {
            Page.HOME -> showKeys()
            Page.SEARCH -> when (val entry = results.getOrNull(cursor)) {
                is Entry.App -> actionsFor(entry.app)
                is Entry.Quick -> editCommand(entry.invocation.rule)
                is Entry.Tool -> openTool(entry.kind, if (entry.kind.timed) "" else entry.argument)
                is Entry.Direct -> copyText(entry.target.value)
                is Entry.Person -> select(entry)
                is Entry.Answer -> Unit
                null -> changeSearchTab(SearchTab.ACTIONS)
                else -> addCommand(entry)
            }
            Page.ACTIONS, Page.PERSON, Page.BINDINGS, Page.PICK_KEY -> back()
            Page.SHELF -> shelf.actions()
            Page.ALARMS, Page.BACKUP -> back()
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
        }
    }

    fun appDetails() { actionApp?.let { details(it.packageName) } }

    private fun details(name: String) {
        start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", name, null)))
    }

    fun bound(letter: Char): LaunchApp? = index.apps.firstOrNull { it.id == bindings[letter] }

    private fun bind(letter: Char, app: LaunchApp?) {
        catalog.bind(letter, app)
        bindings = catalog.bindings()
        message("$letter · ${app?.label ?: "Свободно"}")
    }

    fun clearAppKeys() {
        val app = actionApp ?: return
        bindings.filterValues { it == app.id }.keys.forEach { catalog.bind(it, null) }
        bindings = catalog.bindings()
        page = Page.SEARCH
    }

    fun showKeys() {
        home()
        keyIndex = 0
        page = Page.BINDINGS
    }

    fun pickKey() {
        keyIndex = 0
        page = Page.PICK_KEY
    }

    fun chooseKey(letter: Char) {
        val app = actionApp
        if (page == Page.PICK_KEY && app != null) {
            bind(letter, app)
            home()
        } else {
            browse()
            assigning = letter
            searchTab = SearchTab.APPS
        }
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
        if (item.canReply) replyTarget = item else message("Быстрый ответ недоступен")
    }

    fun stopReply() {
        replyTarget = null
        replyDraft = ""
    }

    fun sendReply() {
        val recipient = replyTarget ?: return
        if (replyDraft.isBlank()) return
        val unchanged = hub.items.any { it.key == recipient.key && it.time == recipient.time }
        if (unchanged && HubStore.reply(activity, recipient.key, replyDraft.trim())) {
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
