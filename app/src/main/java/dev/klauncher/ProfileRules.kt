package dev.klauncher

import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.util.Locale

internal enum class LauncherProfile(val title: String) {
    HOME("Дом"), WORK("Работа"), CAR("Автомобиль"), WEEKEND("Выходные"),
}

internal data class ProfileSchedule(val days: Set<DayOfWeek>, val start: Int, val end: Int) {
    init {
        require(days.isNotEmpty())
        require(start in minutes && end in minutes)
    }

    fun matches(at: ZonedDateTime): Boolean {
        val day = at.dayOfWeek
        val minute = at.hour * 60 + at.minute
        return when {
            start == end -> day in days
            start < end -> day in days && minute in start until end
            // After midnight an overnight interval still belongs to its start day.
            else -> (minute >= start && day in days) || (minute < end && day.minus(1) in days)
        }
    }

    // Sorted ISO weekdays and local minutes, e.g. 12345:540:1080.
    fun encode(): String = days.sorted().joinToString("", postfix = ":$start:$end") { it.value.toString() }

    fun label(): String {
        val sorted = days.sorted()
        val names = sorted.map { dayNames[it.ordinal] }
        val weekdays = when {
            sorted.size == 7 -> "Каждый день"
            sorted.size > 1 && sorted.last().value - sorted.first().value == sorted.size - 1 ->
                "${names.first()}–${names.last()}"
            else -> names.joinToString(", ")
        }
        fun clock(minute: Int) = "%02d:%02d".format(Locale.ROOT, minute / 60, minute % 60)
        val hours = if (start == end) "весь день" else "${clock(start)}–${clock(end)}"
        return "$weekdays · $hours"
    }

    companion object {
        private val minutes = 0 until 24 * 60
        private val dayNames = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
        private val format = Regex("([1-7]{1,7}):([0-9]{1,4}):([0-9]{1,4})")

        fun parse(value: String?): ProfileSchedule? {
            val (digits, from, to) = format.matchEntire(value ?: return null)?.destructured ?: return null
            val start = from.toInt()
            val end = to.toInt()
            if (start !in minutes || end !in minutes) return null
            val days = digits.map { DayOfWeek.of(it.digitToInt()) }.toSet()
            // Reject duplicate or unordered days and noncanonical minute fields.
            return ProfileSchedule(days, start, end).takeIf { it.encode() == value }
        }
    }
}

internal data class ProfileRule(
    val schedule: ProfileSchedule? = null,
    val wifi: String? = null,
    val audio: String? = null,
)

private val profilePriority = listOf(
    LauncherProfile.CAR, LauncherProfile.WORK, LauncherProfile.WEEKEND, LauncherProfile.HOME,
)

internal fun resolveProfile(
    rules: Map<LauncherProfile, ProfileRule>,
    at: ZonedDateTime,
    wifi: String?,
    audio: Set<String>,
): LauncherProfile {
    fun firstMatch(matches: (ProfileRule) -> Boolean) = profilePriority.firstOrNull { rules[it]?.let(matches) == true }
    return firstMatch { !it.audio.isNullOrEmpty() && it.audio in audio }
        ?: firstMatch { !it.wifi.isNullOrEmpty() && it.wifi == wifi }
        ?: firstMatch { it.schedule?.matches(at) == true }
        ?: LauncherProfile.HOME
}
