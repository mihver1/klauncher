package dev.klauncher

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process
import dev.klauncher.catalog.AppSearch
import dev.klauncher.catalog.LaunchApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class Command(val title: String, val aliases: String = "") {
    HUB("Уведомления Hub"), CALENDAR("Календарь KLauncher", "agenda события планы"), BINDINGS("Назначения клавиш"),
    PREFERENCES("Настройки KLauncher", "settings"), ACCENT("Цвет акцента", "accent color"),
    WEATHER("Погода", "weather"), CALENDARS("Календари и CalDAV", "DAVx5 календарь"),
    DEFAULT_HOME("Домашний экран по умолчанию", "home"), NOTIFICATIONS("Доступ к уведомлениям"),
    SETTINGS("Настройки Android"), DETAILS("Разрешения KLauncher"),
    COMMANDS("Команды поиска", "commands префиксы aliases"),
    UPDATES("Обновления KLauncher", "update updates обновить версия"),
    CONTACTS("Поиск контактов", "contacts люди контакты"),
    WIFI("Настройки Wi-Fi", "wifi вайфай"), BLUETOOTH("Настройки Bluetooth", "bt блютуз"),
}

internal sealed class Entry(val title: String, val index: LaunchApp) {
    class App(val app: LaunchApp) : Entry(app.label, app)
    class Action(val command: Command) : Entry(
        command.title, LaunchApp("command:${command.name}", "${command.title} ${command.aliases}".trim(), ""),
    )
    class Shortcut(val shortcut: ShortcutInfo, val parent: LaunchApp) : Entry(
        shortcut.shortLabel.toString(),
        LaunchApp("shortcut:${parent.packageName}/${shortcut.id}",
            "${shortcut.shortLabel} ${parent.label}", parent.packageName),
    )
    class Quick(val invocation: Invocation) : Entry(
        invocation.rule.title, LaunchApp("quick:${invocation.rule.prefix}", invocation.rule.prefix, ""),
    )

    // Ephemeral results never enter the persistent command or key-binding catalog.
    class Answer(val answer: MathAnswer) : Entry(answer.value, LaunchApp("smart:math", "", ""))
    class Direct(val target: SmartTarget) : Entry(when (target.kind) {
        TargetKind.WEB -> "Открыть сайт"
        TargetKind.EMAIL -> "Написать письмо"
        TargetKind.PHONE -> "Набрать номер"
    }, LaunchApp("smart:${target.kind}", "", ""))
    class Person(val hit: PersonHit) : Entry(hit.name, LaunchApp("person:${hit.id}", "", ""))
}

internal enum class SearchTab(val label: String) {
    ALL("Все"), APPS("Приложения"), ACTIONS("Действия"), PEOPLE("Контакты"),
}

internal class SearchIndex(val apps: List<LaunchApp> = emptyList(), shortcuts: List<Entry.Shortcut> = emptyList()) {
    private val commands = Command.entries.filter { BuildConfig.WEATHER_ENABLED || it != Command.WEATHER }
    private val rows = apps.map(Entry::App) + commands.map(Entry::Action) + shortcuts
    private val byId = rows.associateBy { it.index.id }
    private val all = rows.map { it.index }

    fun target(id: String): Entry? = byId[id]

    fun find(query: String, tab: SearchTab, rules: List<QuickRule> = emptyList()): List<Entry> {
        if (tab == SearchTab.PEOPLE) return emptyList() // Supplied asynchronously by ContactsContract.
        if (tab == SearchTab.APPS) return standard(query, tab)
        if (query.trimStart().startsWith("?")) {
            val filter = query.trimStart().drop(1).trim()
            return rules.filter { it.prefix.startsWith(filter, true) || it.title.contains(filter, true) }
                .map { Entry.Quick(Invocation(it)) } + Entry.Action(Command.COMMANDS)
        }
        val hit = rules.matchCommand(query)
        if (hit == null) {
            if (query.isNotBlank()) {
                smartTarget(query)?.let { return listOf(Entry.Direct(it)) }
                smartMath(query)?.let { return listOf(Entry.Answer(it)) }
            }
            return standard(query, tab)
        }
        val row = Entry.Quick(hit)
        if (hit.rule.takesText && query.trimStart().any { it.isWhitespace() }) return listOf(row)
        // Typing a first letter should still find apps. A space explicitly starts an argument.
        val regular = standard(query, tab)
        return if (hit.ready) listOf(row) + regular else regular + row
    }

    fun standard(query: String, tab: SearchTab): List<Entry> = AppSearch.find(all, query).mapNotNull {
        val entry = byId[it.id]
        when (tab) {
            SearchTab.ALL -> entry
            SearchTab.APPS -> entry as? Entry.App
            SearchTab.ACTIONS -> entry?.takeUnless { it is Entry.App }
            SearchTab.PEOPLE -> null
        }
    }
}

// Dynamic shortcuts are available only when the system grants the launcher role.
internal suspend fun Context.loadShortcuts(apps: List<LaunchApp>) = withContext(Dispatchers.IO) {
    val manager = getSystemService(LauncherApps::class.java)
    if (manager == null) return@withContext emptyList<Entry.Shortcut>()
    val parents = apps.associateBy { it.packageName }
    val query = LauncherApps.ShortcutQuery().setQueryFlags(
        LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST,
    )
    try {
        if (!manager.hasShortcutHostPermission()) return@withContext emptyList<Entry.Shortcut>()
        manager.getShortcuts(query, Process.myUserHandle()).orEmpty().mapNotNull { info ->
            val parent = parents[info.`package`] ?: return@mapNotNull null
            if (!info.isEnabled || info.shortLabel.isNullOrBlank()) null else Entry.Shortcut(info, parent)
        }
    } catch (_: SecurityException) {
        emptyList() // The default Home may have changed while the query ran.
    } catch (_: IllegalStateException) {
        emptyList() // The profile may be locked.
    }
}
