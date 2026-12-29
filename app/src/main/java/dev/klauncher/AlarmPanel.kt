package dev.klauncher

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A typed preview never schedules an alarm or asks for access. Only an explicit Enter can do so. */
internal class AlarmPanel(private val activity: MainActivity, private val ui: Launcher) {
    private val store = ToolAlarms(activity)
    private var ticker: Job? = null
    private var requesting = false
    private var needsSettings = false
    private var input = ""
    var kind by mutableStateOf(ToolKind.TIMER); private set
    val timer get() = kind == ToolKind.TIMER
    var pending by mutableStateOf<TimeCommand?>(null); private set
    var enabled by mutableStateOf(false); private set
    var exact by mutableStateOf(false); private set
    var items by mutableStateOf(emptyList<ToolAlarm>()); private set
    var cursor by mutableIntStateOf(0); private set
    var confirming by mutableStateOf<ToolAlarm?>(null); private set
    var scrollStep by mutableIntStateOf(0); private set
    var now by mutableLongStateOf(0L); private set

    fun open(tool: ToolKind) {
        kind = tool
        cursor = 0
        refresh()
        ticker = activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(1000)
                    if (pending == null) tick()
                }
            }
        }
    }

    fun close() {
        ticker?.cancel()
        ticker = null
        requesting = false
        input = ""
        pending = null
        confirming = null
        items = emptyList()
    }

    fun refresh() {
        val available = store.canNotify()
        val precise = store.exact()
        if (pending != null && (enabled != available || exact != precise)) cursor = 0
        enabled = available
        exact = precise
        if (available) needsSettings = false
        tick()
    }

    private fun tick() {
        now = System.currentTimeMillis()
        val selected = items.getOrNull(cursor)?.id
        items = store.active().filter { it.timer == timer }
        if (pending != null) return
        if (selected != null) cursor = items.indexOfFirst { it.id == selected }.coerceAtLeast(0)
        confirming?.let { shown -> confirming = items.find { it.id == shown.id } }
    }

    fun prepare(query: String, command: TimeCommand) {
        input = query
        pending = command
        when {
            enabled && exact -> save(allowDelay = false)
            !enabled && canAsk -> access()
        }
    }

    private val canAsk: Boolean get() = !needsSettings && Build.VERSION.SDK_INT >= 33 &&
        activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    fun permissionResult(granted: Boolean) {
        if (!requesting || ui.page != Page.ALARMS) return
        requesting = false
        needsSettings = !granted && Build.VERSION.SDK_INT >= 33 &&
            !activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        refresh()
        if (granted && enabled && exact && pending != null) save(allowDelay = false)
    }

    fun access() {
        if (requesting) return
        if (!enabled && canAsk) {
            requesting = true
            activity.askNotifications()
            return
        }
        val target = when {
            !enabled -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            !exact && Build.VERSION.SDK_INT >= 31 -> Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.fromParts("package", activity.packageName, null))
            else -> return
        }
        try {
            activity.startActivity(target)
        } catch (_: ActivityNotFoundException) {
            ui.launcherDetails()
        } catch (_: SecurityException) {
            ui.launcherDetails()
        }
    }

    private fun save(allowDelay: Boolean) {
        val command = pending ?: return
        refresh()
        if (!enabled || (!exact && !allowDelay)) return
        // Relative times start at confirmation. Never roll a fixed deadline past a permission dialog.
        val at = command.durationSeconds?.let { now + it * 1000L } ?: command.at.toInstant().toEpochMilli()
        if (at <= now) {
            back()
            ui.message("Это время уже прошло. Уточни время напоминания.")
            return
        }
        val saved = store.schedule(command.title, at, timer, relative = command.durationSeconds != null)
            ?: return ui.message("Не удалось создать сигнал. Проверь разрешения и лимит в ${ToolAlarms.MAX_ITEMS} сигналов.")
        pending = null
        input = ""
        tick()
        cursor = items.indexOfFirst { it.id == saved.id }.coerceAtLeast(0)
        ui.message(if (timer) "Таймер запущен" else "Напоминание создано")
    }

    fun move(delta: Int) {
        if (confirming != null) { scrollStep += delta; return }
        val count = if (pending == null) items.size else if (enabled && !exact) 2 else 1
        cursor = (cursor + delta).mod(count.coerceAtLeast(1))
    }

    fun focus(id: String): Boolean {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return false
        cursor = index
        return true
    }

    fun choose(index: Int) {
        cursor = index
        enter()
    }

    fun enter() {
        val remove = confirming
        when {
            pending != null -> if (!enabled || (!exact && cursor == 0)) access() else save(allowDelay = !exact)
            remove != null -> {
                if (!store.cancel(remove.id)) ui.message("Не удалось отменить сигнал")
                confirming = null
                tick()
            }
            items.isEmpty() -> new()
            else -> askCancel()
        }
    }

    fun askCancel(item: ToolAlarm? = items.getOrNull(cursor)) {
        if (pending != null || confirming != null || item == null) return
        val index = items.indexOfFirst { it.id == item.id }
        if (index < 0) return
        cursor = index
        confirming = item
    }

    fun back() {
        when {
            pending != null -> {
                val query = input
                ui.search()
                ui.changeQuery(query)
            }
            confirming != null -> confirming = null
            else -> if (!ui.backToSearch()) ui.home()
        }
    }

    fun new() {
        val prefix = kind.prefixes.firstOrNull { token -> ui.commands.rules.none { it.prefix == token } }
            ?: return ui.message("Освободи префикс ${kind.prefix} в командах поиска")
        ui.search()
        ui.changeQuery("$prefix ")
    }

    fun key(letter: Char): Boolean {
        when {
            letter == ' ' -> enter()
            confirming != null || pending != null -> return false
            letter == 'N' -> new()
            letter == 'D' -> askCancel()
            letter == 'A' -> access()
            else -> return false
        }
        return true
    }
}
