package dev.klauncher

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import dev.klauncher.catalog.WORK_PREFIX
import dev.klauncher.catalog.workSerial
import dev.klauncher.tasks.taskTitleError
import java.io.StringReader
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import org.json.JSONArray

internal const val MAX_MACRO_STEPS = 8
internal const val MAX_MACROS = 32
internal val macroScreens: List<Command> = listOf(
    Command.HUB, Command.NOTES, Command.TIMERS, Command.REMINDERS,
    Command.CALENDAR, Command.NEW_EVENT, Command.LIBRARY, Command.BINDINGS,
    Command.TASKS,
)

internal enum class MacroKind(val title: String) {
    PROFILE("Профиль"), MASK("Скрыть текст Hub"), TIMER("Таймер"), REMINDER("Напоминание"),
    NOTE("Заметка"), APP("Приложение"), SITE("Сайт HTTPS"), OPEN("Экран лаунчера"),
    TASK("Задача в Inbox");

    val terminal: Boolean get() = this == APP || this == SITE || this == OPEN
}

private fun String.safeLine() = none {
    it.isISOControl() || it == '\u061c' || it in '\u200e'..'\u200f' || it in '\u2028'..'\u202e' ||
        it in '\u2066'..'\u2069' || it == '\u200b' || it == '\ufeff' || it >= '\ufffe'
} && Charsets.UTF_8.newEncoder().canEncode(this)

// Keep the opaque catalog ID intact. Only the live catalog can authorize an app at execution time.
private fun appKey(id: String): Boolean {
    val serial = workSerial(id)
    val component = if (serial == null) id else id.removePrefix("$WORK_PREFIX$serial:")
    return component.none { it == ':' || it == '#' || it.isWhitespace() } && component.count { it == '/' } == 1 &&
        !component.startsWith('/') && !component.endsWith('/')
}

// Validate syntax independently of the time of day, the current zone and any DST transition.
private val midnightUtc = ZonedDateTime.of(2000, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

internal data class MacroStep(val kind: MacroKind, val value: String = "") {
    fun error(): String? {
        if (value.length > 2048 || !value.safeLine()) return "Слишком длинное значение или недопустимые символы"
        return when (kind) {
            MacroKind.PROFILE -> if (LauncherProfile.entries.any { it.name == value }) null else "Выбери профиль"
            MacroKind.MASK -> if (value.isEmpty()) null else "Можно только скрыть текст Hub"
            MacroKind.TIMER -> if (parseTimeCommand(value, true, midnightUtc) != null) null
                else "Укажи длительность, например 25м или 1h30m Фокус"
            MacroKind.REMINDER -> if (value.trimStart().firstOrNull()?.isDigit() == true &&
                parseTimeCommand(value, false, midnightUtc) != null) null
                else "Укажи время без дня и текст, например 18:00 Ужин или 15м Чай"
            MacroKind.NOTE -> if (value.isNotBlank() && value.length <= 512) null
                else "Заметка: одна строка от 1 до 512 знаков"
            MacroKind.TASK -> taskTitleError(value)
            MacroKind.APP -> if (appKey(value)) null else "Выбери приложение"
            MacroKind.SITE -> if (value.startsWith("https://") && smartTarget(value) == SmartTarget(TargetKind.WEB, value)) null
                else "Укажи адрес https:// без логина и пароля"
            MacroKind.OPEN -> if (macroScreens.any { it.name == value }) null else "Выбери экран лаунчера"
        }
    }
}

private val macroId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

internal data class Macro(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val steps: List<MacroStep> = emptyList(),
) {
    fun nameError(): String? {
        if (name.length !in 1..40 || name != name.trim()) return "Название: от 1 до 40 знаков без пробелов по краям"
        if (!name.safeLine()) return "Убери недопустимые символы из названия"
        return null
    }

    fun error(): String? {
        if (!macroId.matches(id)) return "Некорректный идентификатор макроса"
        nameError()?.let { return it }
        if (steps.size !in 2..MAX_MACRO_STEPS) return "Добавь от 2 до $MAX_MACRO_STEPS шагов"
        for ((index, step) in steps.withIndex()) {
            step.error()?.let { return "Шаг ${index + 1}: $it" }
            if (step.kind.terminal && index != steps.lastIndex) return "${step.kind.title} — только последним шагом"
        }
        if (steps.count { it.kind == MacroKind.PROFILE } > 1) return "Профиль можно сменить только один раз"
        if (steps.count { it.kind == MacroKind.MASK } > 1) return "Скрыть текст Hub можно только один раз"
        return null
    }
}

// Fixed positions, not JSON objects: [name, [kind, value], ...]. No duplicate keys or optional fields.
private fun Macro.record() = JSONArray().apply {
    put(name)
    for (step in steps) put(JSONArray().put(step.kind.name).put(step.value))
}.toString()

private fun JsonReader.field(): String {
    require(peek() == JsonToken.STRING)
    return nextString()
}

private fun decodeMacro(id: String?, raw: Any?): Macro? {
    if (id == null || !macroId.matches(id) || raw !is String || raw.length > 16 * 1024) return null
    return try {
        JsonReader(StringReader(raw)).use { reader ->
            reader.beginArray()
            val name = reader.field()
            val steps = buildList {
                while (reader.hasNext()) {
                    require(size < MAX_MACRO_STEPS)
                    reader.beginArray()
                    add(MacroStep(MacroKind.valueOf(reader.field()), reader.field()))
                    reader.endArray()
                }
            }
            reader.endArray()
            // JsonReader accepts unknown escapes. Only accept our own complete, canonical records.
            Macro(id, name, steps).takeIf { it.error() == null && it.record() == raw }
        }
    } catch (_: Exception) {
        null
    }
}

/** One local, backup-excluded preference per macro. A damaged record cannot hide its neighbours. */
internal class MacroStore(context: Context) {
    private val prefs = context.getSharedPreferences("local_macros", Context.MODE_PRIVATE)
    private val byName = compareBy<Macro, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
    private val state = mutableStateOf(prefs.all.mapNotNull { (id, raw) -> decodeMacro(id, raw) }
        .sortedBy { it.id }.toSortedSet(byName).take(MAX_MACROS))
    val items: List<Macro> get() = state.value

    fun save(macro: Macro): String? {
        macro.error()?.let { return it }
        val others = items.filterNot { it.id == macro.id }
        if (others.size >= MAX_MACROS) return "Уже $MAX_MACROS макроса. Сначала удали ненужный"
        if (others.any { it.name.equals(macro.name, ignoreCase = true) }) return "Макрос с таким названием уже есть"
        val saved = macro.copy(steps = macro.steps.toList())
        prefs.edit { putString(saved.id, saved.record()) }
        state.value = (others + saved).sortedWith(byName)
        return null
    }

    fun remove(id: String) {
        prefs.edit { remove(id) }
        state.value = items.filterNot { it.id == id }
    }
}
