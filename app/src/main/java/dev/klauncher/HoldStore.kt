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
}

/** Values are inert identifiers or validated data, never Android intents or executable code. */
internal data class HoldAction(val kind: HoldKind, val value: String = "") {
    val encoded get() = "${kind.name}:$value"
    val needsCatalog get() = kind == HoldKind.APP || kind == HoldKind.SHORTCUT || kind == HoldKind.COMMAND
    val portable get() = kind != HoldKind.DIAL && kind != HoldKind.SMS &&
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

/** Plain app slots keep the original 0.7 format. Change both layers in one preferences edit. */
internal class HoldStore(context: Context, catalog: AppCatalog) {
    private val prefs = context.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
    var values by mutableStateOf(buildMap {
        for ((key, id) in catalog.bindings()) put(HoldSlot(key), HoldAction(HoldKind.APP, id))
        val obj = runCatching { JSONObject(prefs.getString("holds", "{}")!!) }.getOrNull()
        if (obj != null) for (key in obj.keys()) {
            val slot = runCatching { HoldSlot.parse(key) }.getOrNull() ?: continue
            val action = runCatching { HoldAction.parse(obj.get(key) as String) }.getOrNull() ?: continue
            if (action.kind != HoldKind.APP || slot.shift) put(slot, action)
        }
    }); private set

    operator fun get(slot: HoldSlot) = values[slot]
    fun appKeys(id: String) = values.filterValues { it.kind == HoldKind.APP && it.value == id }.keys
    fun clearApp(id: String) = replace(values - appKeys(id))
    fun save(slot: HoldSlot, action: HoldAction?) = replace(if (action == null) values - slot else values + (slot to action))

    // Follow renames, and never silently reuse a deleted prefix for a future, unrelated command.
    fun updateCommand(before: String, after: String?, rules: List<QuickRule>) {
        val old = HoldAction(HoldKind.COMMAND, before)
        val next = values.toMutableMap()
        for ((slot, action) in values) if (action == old) {
            if (after == null) next.remove(slot) else next[slot] = old.copy(value = after)
        }
        replace(next, rules)
    }

    private fun replace(next: Map<HoldSlot, HoldAction>, rules: List<QuickRule>? = null) {
        prefs.edit {
            if (rules != null) putString("rules", rulesJson(rules).toString())
            putString("bindings", bindingsJson(next.plainApps()).toString())
            putString("holds", holdsJson(next.extraHolds()).toString())
        }
        values = next
    }
}

internal fun Map<HoldSlot, HoldAction>.plainApps() = entries.filter { !it.key.shift && it.value.kind == HoldKind.APP }
    .associate { it.key.letter to it.value.value }

internal fun Map<HoldSlot, HoldAction>.extraHolds() = entries.filter { it.key.shift || it.value.kind != HoldKind.APP }
    .associate { it.key.title to it.value.encoded }
