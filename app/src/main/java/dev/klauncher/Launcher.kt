package dev.klauncher

import android.content.ActivityNotFoundException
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
import java.time.ZonedDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class Page { HOME, SEARCH, HUB, ACTIONS, PICK_KEY, BINDINGS, PREFERENCES, CALENDAR }
internal enum class HubTab(val label: String) { ALL("Все"), PEOPLE("Люди"), OTHER("Прочее") }

/** Main-thread state shared by physical keys, touch and accessibility actions. */
internal class Launcher(
    private val activity: MainActivity,
    val weather: WeatherState = WeatherState(activity, activity.lifecycleScope),
) {
    val prefs = Preferences(activity, this)
    val planner = CalendarPanel(activity, this)
    private val catalog = AppCatalog(activity)
    private var indexing: Job? = null
    private var calendarQuery: Job? = null
    private var toast: Toast? = null
    private var index by mutableStateOf(SearchIndex())
    var ready by mutableStateOf(false); private set
    var page by mutableStateOf(Page.HOME); private set
    var now by mutableStateOf(ZonedDateTime.now()); private set
    var agenda by mutableStateOf(Agenda()); private set
    var hub by mutableStateOf(HubState()); private set
    var hubAllowed by mutableStateOf(false); private set
    var query by mutableStateOf(""); private set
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
    val results by derivedStateOf { index.find(query, searchTab) }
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
            index = SearchIndex(apps, activity.loadShortcuts(apps))
            ready = true
            cursor = cursor.coerceAtMost((results.size - 1).coerceAtLeast(0))
        }
    }

    fun refreshDay(at: ZonedDateTime = ZonedDateTime.now()) {
        now = at
        calendarQuery?.cancel()
        calendarQuery = activity.lifecycleScope.launch { agenda = activity.readAgenda(at, prefs.selected) }
        prefs.refreshSources()
        if (page == Page.CALENDAR) planner.refresh()
    }

    fun refreshPermissions() {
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
        stopReply()
        assigning = null
        actionApp = null
        page = Page.HOME
        cursor = 0
        query = ""
        searchTab = SearchTab.ALL
    }

    fun showPreferences(section: Section = Section.ROOT) {
        home()
        page = Page.PREFERENCES
        prefs.open(section)
    }

    fun showHub() {
        home()
        hubTab = HubTab.ALL
        selectedKey = notices.firstOrNull()?.key
        page = Page.HUB
    }

    fun search() {
        home()
        page = Page.SEARCH
    }

    fun type(ch: Char) {
        if (page == Page.HOME) search()
        if (page != Page.SEARCH || ch.isISOControl()) return
        query = (query + ch).take(80)
        cursor = 0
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
            Page.HOME -> if (delta > 0) search() else showHub()
            Page.SEARCH -> cursor = step(cursor, results.size)
            Page.HUB -> {
                val i = notices.indexOfFirst { it.key == selectedKey }.coerceAtLeast(0)
                selectedKey = notices.getOrNull(step(i, notices.size))?.key
            }
            Page.ACTIONS -> actionIndex = step(actionIndex, 4)
            Page.PICK_KEY, Page.BINDINGS -> keyIndex = step(keyIndex, 26)
            Page.PREFERENCES -> prefs.move(delta)
            Page.CALENDAR -> return planner.move(delta)
        }
        return true
    }

    fun tab(delta: Int) {
        when (page) {
            Page.SEARCH -> changeSearchTab(SearchTab.entries[(searchTab.ordinal + delta).mod(SearchTab.entries.size)])
            Page.HUB -> changeHubTab(HubTab.entries[(hubTab.ordinal + delta).mod(HubTab.entries.size)])
            Page.CALENDAR -> planner.changeDay(delta)
            else -> move(delta)
        }
    }

    fun changeSearchTab(value: SearchTab) {
        if (assigning == null) searchTab = value
        cursor = 0
    }

    fun changeHubTab(value: HubTab) {
        hubTab = value
        selectedKey = notices.firstOrNull()?.key
    }

    fun enter() {
        when (page) {
            Page.HOME -> search()
            Page.SEARCH -> results.getOrNull(cursor)?.let { select(it) }
            Page.ACTIONS -> runAction(actionIndex)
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
            page == Page.SEARCH && query.isNotEmpty() -> {
                query = query.dropLast(1)
                cursor = 0
            }
            page == Page.BINDINGS -> bind(selectedLetter, null)
            else -> back()
        }
    }

    fun back() {
        when {
            replyTarget != null -> stopReply()
            page == Page.PREFERENCES -> prefs.back()
            page == Page.CALENDAR -> planner.back()
            page == Page.PICK_KEY -> page = Page.ACTIONS
            page == Page.ACTIONS -> page = Page.SEARCH
            else -> home()
        }
    }

    fun select(entry: Entry) {
        when (entry) {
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
                else -> changeSearchTab(SearchTab.ACTIONS)
            }
            Page.ACTIONS, Page.BINDINGS, Page.PICK_KEY, Page.PREFERENCES -> back()
            Page.CALENDAR -> planner.edit()
            Page.HUB -> changeHubTab(HubTab.ALL)
        }
    }

    fun actionsFor(app: LaunchApp) {
        if (assigning != null) return
        actionApp = app
        actionIndex = 0
        page = Page.ACTIONS
    }

    fun runAction(choice: Int) {
        when (choice) {
            0 -> pickKey()
            1 -> appDetails()
            2 -> clearAppKeys()
            3 -> actionApp?.let { launch(it) }
        }
    }

    fun appDetails() { actionApp?.let { details(it.packageName) } }

    private fun details(name: String) = start(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", name, null)),
    )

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
            search()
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

    private fun start(vararg candidates: Intent) {
        for (intent in candidates) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // Some firmware only exposes the parent settings screen.
            } catch (_: SecurityException) {
                // The OEM might not export a specific settings activity.
            }
        }
        message("На этом устройстве действие недоступно")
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
