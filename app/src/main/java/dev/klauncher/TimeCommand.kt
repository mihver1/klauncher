package dev.klauncher

import java.time.DateTimeException
import java.time.ZonedDateTime

internal data class TimeCommand(
    val title: String,
    val at: ZonedDateTime,
    val durationSeconds: Long? = null,
)

private const val MAX_SECONDS = 365 * 86_400L
private val clockTime = Regex("""([01]?[0-9]|2[0-3]):([0-5][0-9])""")
// Even a year expressed in seconds needs only eight digits. Bound before multiplying.
private val durationPart = Regex("""([0-9]{1,8})([a-zа-я]+)""")

internal fun parseTimeCommand(argument: String, timer: Boolean, now: ZonedDateTime): TimeCommand? {
    if (argument.length !in 1..512 || argument.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) return null
    val first = argument.trim().splitWord()
    val day = when (first.first) {
        "сегодня", "today" -> 0L
        "завтра", "tomorrow" -> 1L
        else -> null
    }
    val (time, title) = if (day == null) first else first.second.splitWord()
    if (!timer && title.isEmpty()) return null
    // Don't silently turn “1h 30m” into a one-hour timer named “30m”.
    if (title.firstOrNull()?.isDigit() == true) {
        val next = title.takeWhile { !it.isWhitespace() }.lowercase()
        if (clockTime.matches(next) || durationSeconds(next) != null) return null
    }

    return try {
        if (':' in time) {
            if (timer) return null
            val at = nextClock(time, day, now) ?: return null
            TimeCommand(title, at)
        } else {
            if (day != null) return null
            val seconds = durationSeconds(time) ?: return null
            TimeCommand(title.ifEmpty { "Таймер" }, now.plusSeconds(seconds), seconds)
        }
    } catch (_: DateTimeException) {
        null // The requested instant is beyond the supported date range.
    }
}

private fun String.splitWord(): Pair<String, String> {
    val word = takeWhile { !it.isWhitespace() }
    return word.lowercase() to drop(word.length).trimStart()
}

private fun durationSeconds(text: String): Long? {
    var total = 0L
    var previous = Long.MAX_VALUE
    var index = 0
    while (index < text.length) {
        val part = durationPart.matchAt(text, index) ?: return null
        val (number, unit) = part.destructured
        val scale = when (unit) {
            "d", "day", "days", "д", "дн", "день", "дня", "дней", "сутки", "суток" -> 86_400L
            "h", "hr", "hour", "hours", "ч", "час", "часа", "часов" -> 3_600L
            "m", "min", "minute", "minutes", "м", "мин", "минута", "минуты", "минут" -> 60L
            "s", "sec", "second", "seconds", "с", "сек", "секунда", "секунды", "секунд" -> 1L
            else -> return null
        }
        val amount = number.toLong()
        if (amount == 0L || scale >= previous) return null
        // 90m is fine, but 1h90m and 1d24h are not.
        if (index > 0 && amount >= (if (scale == 3_600L) 24 else 60)) return null
        total += amount * scale
        previous = scale
        index += part.value.length
    }
    return total.takeIf { it in 1L..MAX_SECONDS }
}

private fun nextClock(time: String, day: Long?, now: ZonedDateTime): ZonedDateTime? {
    val (hour, minute) = clockTime.matchEntire(time)?.destructured ?: return null
    val today = now.toLocalDate().atTime(hour.toInt(), minute.toInt())
    for (days in (day ?: 0L)..(day ?: 1L)) {
        val local = today.plusDays(days)
        // Never shift a missing wall time through a DST gap. In an overlap either
        // occurrence may still be ahead of us, even if the clock reads later now.
        val offsets = now.zone.rules.getValidOffsets(local)
        if (offsets.isEmpty() && local > now.toLocalDateTime()) return null
        for (offset in offsets) {
            val at = ZonedDateTime.ofStrict(local, offset, now.zone)
            if (at.isAfter(now)) return at
        }
    }
    return null
}
