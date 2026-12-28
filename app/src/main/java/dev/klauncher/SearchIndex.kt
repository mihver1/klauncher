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
}

internal enum class SearchTab(val label: String) { ALL("Все"), APPS("Приложения"), ACTIONS("Действия") }

internal class SearchIndex(val apps: List<LaunchApp> = emptyList(), shortcuts: List<Entry.Shortcut> = emptyList()) {
    private val commands = Command.entries.filter { BuildConfig.WEATHER_ENABLED || it != Command.WEATHER }
    private val rows = apps.map(Entry::App) + commands.map(Entry::Action) + shortcuts
    private val byId = rows.associateBy { it.index.id }
    private val all = rows.map { it.index }

    fun find(query: String, tab: SearchTab): List<Entry> = AppSearch.find(all, query).mapNotNull {
        val entry = byId[it.id]
        when (tab) {
            SearchTab.ALL -> entry
            SearchTab.APPS -> entry as? Entry.App
            SearchTab.ACTIONS -> entry?.takeUnless { it is Entry.App }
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
