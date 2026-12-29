package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit

internal enum class HomeBlock(val title: String, val detail: String) {
    WEATHER("Погода", "На первом месте — рядом с часами"),
    STATUS("Батарея и сеть", "Заряд и тип подключения"),
    CALENDAR("Календарь", "Встречи и ход текущей встречи"),
    TOOLS("Таймеры и напоминания", "Отсчёт и ближайшее напоминание"),
    ALARM("Будильник Android", "Если в системе назначен будильник"),
    NOTE("Закреплённая заметка", "P · Выбрать заметку для показа"),
    HUB("Hub", "Уведомления по приложениям"),
    MEDIA("Медиаплеер", "Скрыт в приватном режиме Hub"),
    TASKS("Задачи", "План на сегодня и фокус");

    val available get() = this != WEATHER || BuildConfig.WEATHER_ENABLED
}

/** Only the block order, switches and an explicitly chosen note ID belong to this device. */
internal class HomeLayout(context: Context, profile: LauncherProfile = LauncherProfile.HOME, private val notes: () -> List<SavedText>) {
    constructor(activity: MainActivity, profile: LauncherProfile) : this(activity, profile, {
        activity.launcher.shelf.matches(ToolKind.NOTE, "")
    })

    private val prefs = context.getSharedPreferences(
        if (profile == LauncherProfile.HOME) "home_layout" else "home_layout.${profile.name}", Context.MODE_PRIVATE,
    )

    init {
        // Respect hidden blocks on first use. Never copy the chosen personal note into another mode.
        if (profile != LauncherProfile.HOME && !prefs.contains("initialized")) {
            val home = context.getSharedPreferences("home_layout", Context.MODE_PRIVATE).all
            prefs.edit {
                putString("order", home["order"] as? String)
                putString("hidden", home["hidden"] as? String)
                putBoolean("initialized", true)
            }
        }
    }

    private fun read(key: String) = (prefs.all[key] as? String).orEmpty().split(',').mapNotNull { name ->
        HomeBlock.entries.find { it.name == name }
    }

    // Preserve the Weather slot across flavor changes, and append newly introduced blocks once.
    private var order by mutableStateOf((read("order") + HomeBlock.entries).distinct())
    private var hidden by mutableStateOf(read("hidden").toSet())
    var noteId by mutableStateOf((prefs.all["note"] as? String)?.takeIf { it.isNotBlank() }); private set
    var cursor by mutableIntStateOf(0); private set
    var picking by mutableStateOf(false); private set
    val blocks get() = order.filter { it.available }
    val choices get() = if (picking) notes().filter { it.pinned } else emptyList()
    val preview get() = noteId?.let { id -> notes().find { it.pinned && it.id == id } }

    fun enabled(block: HomeBlock) = block.available &&
        (if (block == HomeBlock.NOTE) noteId != null else block !in hidden)

    fun open() {
        picking = false
        cursor = 0
    }

    fun move(delta: Int): Boolean {
        val count = if (picking) choices.size else blocks.size
        cursor = (cursor + delta).mod(count.coerceAtLeast(1))
        return true
    }

    fun reorder(index: Int, delta: Int) {
        val visible = blocks
        val next = visible.getOrNull(index + delta) ?: return
        val from = order.indexOf(visible[index])
        val to = order.indexOf(next)
        order = order.toMutableList().apply { this[from] = next; this[to] = visible[index] }
        cursor = index + delta
        prefs.edit { putString("order", order.joinToString(",") { it.name }) }
    }

    private fun pickNote() {
        picking = !picking
        cursor = if (picking) choices.indexOfFirst { it.id == noteId }.coerceAtLeast(0)
            else blocks.indexOf(HomeBlock.NOTE)
    }

    fun choose(index: Int) {
        cursor = index
        enter()
    }

    fun enter() {
        if (picking) {
            choices.getOrNull(cursor)?.let {
                noteId = it.id
                prefs.edit { putString("note", noteId) }
            }
            pickNote()
            return
        }
        val block = blocks[cursor]
        if (block == HomeBlock.NOTE) {
            if (noteId == null) return pickNote()
            noteId = null
            prefs.edit { remove("note") }
        } else {
            hidden = if (block in hidden) hidden - block else hidden + block
            prefs.edit { putString("hidden", hidden.joinToString(",") { it.name }) }
        }
    }

    private fun reset() {
        order = HomeBlock.entries
        hidden = emptySet()
        noteId = null
        prefs.edit { clear(); putBoolean("initialized", true) }
        open()
    }

    fun key(letter: Char): Boolean {
        when (letter) {
            'J' -> return move(1)
            'K' -> return move(-1)
            ' ' -> enter()
            'P' -> pickNote()
            'U' -> if (picking) return false else reorder(cursor, -1)
            'D' -> if (picking) return false else reorder(cursor, 1)
            'R' -> if (picking) return false else reset()
            else -> return false
        }
        return true
    }
}
