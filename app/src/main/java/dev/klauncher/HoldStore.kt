package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit
import dev.klauncher.catalog.AppCatalog
import dev.klauncher.catalog.WORK_PREFIX
import dev.klauncher.catalog.bindingsJson
import org.json.JSONObject

internal data class HoldSlot(val letter: Char, val shift: Boolean = false) {
    init { require(letter in 'A'..'Z') }
    val title get() = if (shift) "Shift+$letter" else letter.toString()

    companion object {
        fun parse(key: String): HoldSlot {
            val slot = HoldSlot(key.last(), key.startsWith("Shift+"))
            require(key == slot.title)
            return slot
        }
    }
}

internal enum class HoldKind(val letter: Char, val title: String, val hint: String) {
    APP('A', "Приложение", "Поиск по названию"),
    SHORTCUT('S', "Ярлык Android", "Действие приложения"),
    DIAL('D', "Набрать номер", "Контакт · без звонка"),
    SMS('M', "Написать SMS", "Контакт · без отправки"),
    NOTE('N', "Новая заметка", "Открыть редактор"),
    EVENT('E', "Новое событие", "Открыть календарь"),
    TIMER('T', "Таймер", "Задать длительность"),
    SETTINGS('I', "Настройки Android", "Система, Wi-Fi, Bluetooth"),
    COMMAND('C', "Своя команда", "Из команд поиска"),
    SITE('W', "Открыть сайт", "Ссылка HTTPS"),
    PROFILE('P', "Смена профиля", "Для всех профилей · выбор или цикл"),
    MACRO('B', "Макрос", "Несколько шагов по удержанию"),
}

/** Values are inert identifiers or validated data, never Android intents or executable code. */
internal data class HoldAction(val kind: HoldKind, val value: String = "") {
    val encoded get() = "${kind.name}:$value"
    val needsCatalog get() = kind == HoldKind.APP || kind == HoldKind.SHORTCUT || kind == HoldKind.COMMAND
    val portable get() = kind != HoldKind.PROFILE && kind != HoldKind.MACRO && kind != HoldKind.DIAL && kind != HoldKind.SMS &&
        !(kind == HoldKind.APP && value.startsWith(WORK_PREFIX))

    companion object {
        val settings = listOf(Command.SETTINGS, Command.WIFI, Command.BLUETOOTH, Command.NOTIFICATIONS,
            Command.DEFAULT_HOME, Command.DETAILS)
        fun parse(text: String): HoldAction {
            require(':' in text)
            return HoldAction(HoldKind.valueOf(text.substringBefore(':')), text.substringAfter(':'))
        }
    }
}

internal fun holdsJson(values: Map<String, String>) = JSONObject().apply {
    for ((key, value) in values) put(key, value)
}

/** Home keeps the two legacy maps. Other layers and the reversible shared overlay live in the same transaction. */
internal class HoldStore(context: Context, private val catalog: AppCatalog, initial: LauncherProfile = LauncherProfile.HOME) {
    private val prefs = context.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
    private var profile = initial
    private var switches by mutableStateOf(readSlots(SWITCHES).filterValues { it.kind == HoldKind.PROFILE && it.value in profileTargets })
    var local by mutableStateOf(read(initial)); private set
    val values get() = local + switches
    operator fun get(slot: HoldSlot) = switches[slot] ?: local[slot]
    fun appKeys(id: String) = values.filterValues { it.kind == HoldKind.APP && it.value == id }.keys
    fun clearApp(id: String) = replace(local.filterValues { it != HoldAction(HoldKind.APP, id) })

    private fun readSlots(name: String): Map<HoldSlot, HoldAction> = buildMap {
        val obj = runCatching { JSONObject(prefs.getString(name, "{}")!!) }.getOrNull() ?: return@buildMap
        for (key in obj.keys()) {
            val slot = runCatching { HoldSlot.parse(key) }.getOrNull() ?: continue
            val action = runCatching { HoldAction.parse(obj.get(key) as String) }.getOrNull() ?: continue
            put(slot, action)
        }
    }

    fun read(owner: LauncherProfile): Map<HoldSlot, HoldAction> = buildMap {
        if (owner == LauncherProfile.HOME) {
            for ((key, id) in catalog.bindings()) put(HoldSlot(key), HoldAction(HoldKind.APP, id))
        }
        val name = if (owner == LauncherProfile.HOME) "holds" else "holds.${owner.name}"
        for ((slot, action) in readSlots(name)) {
            if (action.kind == HoldKind.PROFILE) continue
            if (owner != LauncherProfile.HOME || action.kind != HoldKind.APP || slot.shift) put(slot, action)
        }
    }

    fun activate(owner: LauncherProfile) {
        profile = owner
        local = read(owner)
    }

    fun save(slot: HoldSlot, action: HoldAction?) {
        if (action?.kind == HoldKind.PROFILE || slot in switches) {
            // An ordinary assignment must never silently remove a shortcut in all four profiles.
            require(action == null || (action.kind == HoldKind.PROFILE && action.value in profileTargets))
            switches = if (action == null) switches - slot else switches + (slot to action)
            prefs.edit { putString(SWITCHES, encodeSlots(switches)) }
        } else replace(if (action == null) local - slot else local + (slot to action))
    }

    private fun replace(next: Map<HoldSlot, HoldAction>) {
        prefs.edit { for ((key, value) in encoded(profile, next)) putString(key, value) }
        local = next
    }

    fun clearMacro(id: String) = updateLocal(HoldAction(HoldKind.MACRO, id), null)

    fun updateCommand(before: String, after: String?, rules: List<QuickRule>) {
        updateLocal(HoldAction(HoldKind.COMMAND, before), after, rules)
    }

    // Commands and macros are shared. Update inactive profiles and slots under shared switches too.
    private fun updateLocal(old: HoldAction, after: String?, rules: List<QuickRule>? = null) {
        prefs.edit {
            if (rules != null) putString("rules", rulesJson(rules).toString())
            for (owner in LauncherProfile.entries) {
                val slots = read(owner)
                if (old !in slots.values) continue
                val next = slots.toMutableMap()
                for ((slot, action) in slots) if (action == old) {
                    if (after == null) next.remove(slot) else next[slot] = old.copy(value = after)
                }
                for ((key, value) in encoded(owner, next)) putString(key, value)
            }
        }
        local = read(profile)
    }

    companion object {
        private const val SWITCHES = "profile_switches"
        private fun encodeSlots(slots: Map<HoldSlot, HoldAction>) =
            holdsJson(slots.entries.associate { it.key.title to it.value.encoded }).toString()

        fun encoded(owner: LauncherProfile, slots: Map<HoldSlot, HoldAction>) = if (owner == LauncherProfile.HOME) {
            mapOf("bindings" to bindingsJson(slots.plainApps()).toString(), "holds" to holdsJson(slots.extraHolds()).toString())
        } else mapOf("holds.${owner.name}" to encodeSlots(slots))
    }
}

internal fun Map<HoldSlot, HoldAction>.plainApps() = entries.filter { !it.key.shift && it.value.kind == HoldKind.APP }
    .associate { it.key.letter to it.value.value }

internal fun Map<HoldSlot, HoldAction>.extraHolds() = entries.filter { it.key.shift || it.value.kind != HoldKind.APP }
    .associate { it.key.title to it.value.encoded }
