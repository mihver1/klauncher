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
    NOTES("Заметки", "notes блокнот"), SNIPPETS("Избранное буфера", "clip clipboard шаблоны"),
    REMINDERS("Напоминания", "remind reminders"), TIMERS("Таймеры", "timer timers"),
    BACKUP("Резервная копия", "backup экспорт импорт восстановление"),
    WIFI("Настройки Wi-Fi", "wifi вайфай"), BLUETOOTH("Настройки Bluetooth", "bt блютуз"),
    NEW_EVENT("Новое событие", "event встреча создать"), LAYOUT("Блоки экрана", "layout dashboard виджеты"),
    LIBRARY("Библиотека приложений", "library папки избранное скрытые недавние"),
    VOICE("Голосовой ввод", "voice голос микрофон gigaam"),
    SOURCES("Источники поиска", "sources файлы файл file files"),
    PROFILES("Профили", "profiles profile режимы переключение"),
    MACROS("Макросы", "macros macro автоматизация сценарии"),
    TASKS("Задачи", "todo tasks дела очереди сегодня фокус"),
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
    class TaskCommand(val tab: TaskTab, val argument: String = "") : Entry(
        argument.ifEmpty { if (tab == TaskTab.ALL) Command.TASKS.title else tab.label },
        LaunchApp("tasks:$tab", "", ""),
    )
    class Sequence(val id: String, name: String) : Entry(name, LaunchApp("macro:$id", name, ""))
    class Tool(val kind: ToolKind, val argument: String, val saved: SavedText? = null) : Entry(
        saved?.text ?: kind.command.title, LaunchApp("tool:$kind:${saved?.id.orEmpty()}", "", ""),
    )
    class Answer(val answer: MathAnswer) : Entry(answer.value, LaunchApp("smart:math", "", ""))
    class Direct(val target: SmartTarget) : Entry(when (target.kind) {
        TargetKind.WEB -> "Открыть сайт"
        TargetKind.EMAIL -> "Написать письмо"
        TargetKind.PHONE -> "Набрать номер"
    }, LaunchApp("smart:${target.kind}", "", ""))
    class Person(val hit: PersonHit) : Entry(hit.name, LaunchApp("person:${hit.id}", "", ""))
    class Local(val hit: LocalHit) : Entry(hit.label, LaunchApp(hit.key, "", ""))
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
            val builtIns = ToolKind.entries.filter { tool ->
                tool.prefixes.any { it.startsWith(filter, true) } || tool.command.title.contains(filter, true)
            }.map { it.command } + listOf(Command.BACKUP, Command.TASKS).filter {
                val token = if (it == Command.TASKS) "todo" else "backup"
                token.startsWith(filter, true) || it.title.contains(filter, true)
            }
            return rules.filter { it.prefix.startsWith(filter, true) || it.title.contains(filter, true) }
                .map { Entry.Quick(Invocation(it)) } + builtIns.map(Entry::Action) + Entry.Action(Command.COMMANDS)
        }
        val hit = rules.matchCommand(query)
        if (hit == null) {
            if (query.isNotBlank()) {
                // Never interpret an argument rejected by an existing custom alias as a new tool.
                val input = query.trimStart()
                val token = input.takeWhile { !it.isWhitespace() }.lowercase()
                val taskTab = when (token) {
                    "todo" -> TaskTab.ALL
                    "today" -> TaskTab.TODAY
                    "queues" -> TaskTab.QUEUES
                    "focus" -> TaskTab.FOCUS
                    else -> null
                }
                if (taskTab != null && rules.none { it.prefix == token }) {
                    val argument = input.dropWhile { !it.isWhitespace() }.trim()
                    if (taskTab == TaskTab.ALL || argument.isEmpty()) {
                        val row = Entry.TaskCommand(taskTab, argument)
                        if (argument.isNotEmpty()) return listOf(row)
                        return listOf(row) + standard(query, tab).filterNot { it is Entry.Action && it.command == Command.TASKS }
                    }
                }
                val tool = ToolKind.entries.firstOrNull { token in it.prefixes }
                if (tool != null && rules.none { it.prefix == token }) {
                    val row = Entry.Tool(tool, input.dropWhile { !it.isWhitespace() }.trim())
                    if (input.any { it.isWhitespace() }) return listOf(row)
                    return listOf(row) + standard(query, tab).filterNot { it is Entry.Action && it.command == tool.command }
                }
                if (input.trimEnd().equals("backup", true)) {
                    return listOf(Entry.Action(Command.BACKUP)) + standard(query, tab)
                        .filterNot { it is Entry.Action && it.command == Command.BACKUP }
                }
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

// Multiple launcher activities can share a package. Do not leak a hidden activity’s shortcut
// through a visible sibling, or reparent a personal shortcut to a work-profile copy.
internal fun shortcutRows(apps: List<LaunchApp>, infos: List<ShortcutInfo>): List<Entry.Shortcut> {
    val parents = apps.filterNot { it.isWork }.groupBy { it.packageName }
    return infos.mapNotNull { info ->
        if (info.userHandle != Process.myUserHandle() || !info.isEnabled || info.shortLabel.isNullOrBlank()) {
            return@mapNotNull null
        }
        val candidates = parents[info.`package`] ?: return@mapNotNull null
        val component = info.activity?.flattenToString()
        val parent = if (component == null) candidates.singleOrNull() else candidates.find { it.id == component }
        parent?.let { Entry.Shortcut(info, it) }
    }.distinctBy { it.index.id }
}

// Dynamic shortcuts are available only when the system grants the launcher role.
internal suspend fun Context.loadShortcuts(apps: List<LaunchApp>) = withContext(Dispatchers.IO) {
    val manager = getSystemService(LauncherApps::class.java)
    if (manager == null) return@withContext emptyList<Entry.Shortcut>()
    val query = LauncherApps.ShortcutQuery().setQueryFlags(
        LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST,
    )
    try {
        if (!manager.hasShortcutHostPermission()) return@withContext emptyList<Entry.Shortcut>()
        shortcutRows(apps, manager.getShortcuts(query, Process.myUserHandle()).orEmpty())
    } catch (_: SecurityException) {
        emptyList() // The default Home may have changed while the query ran.
    } catch (_: IllegalStateException) {
        emptyList() // The profile may be locked.
    }
}
