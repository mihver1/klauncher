package dev.klauncher

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

internal data class EventTimes(val from: String, val until: String) {
    companion object {
        private val date = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
        private val dateTime = DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)

        fun forNew(day: LocalDate, now: ZonedDateTime): EventTimes {
            var start = if (day == now.toLocalDate()) {
                now.withSecond(0).withNano(0).plusMinutes(30L - now.minute % 30)
            } else day.atTime(9, 0).atZone(now.zone)
            // A new meeting has no original offset to disambiguate a repeated clock time.
            fun ambiguous(t: ZonedDateTime) = t.zone.rules.getValidOffsets(t.toLocalDateTime()).size > 1
            while (ambiguous(start) || ambiguous(start.plusHours(1))) start = start.plusMinutes(30)
            return EventTimes(dateTime.format(start), dateTime.format(start.plusHours(1)))
        }

        fun format(start: Long, end: Long, allDay: Boolean, zone: ZoneId): EventTimes {
            if (allDay) {
                // CalendarContract stores whole days as a half-open interval at UTC midnight.
                val first = Instant.ofEpochMilli(start).atZone(ZoneOffset.UTC).toLocalDate()
                val last = Instant.ofEpochMilli(end).atZone(ZoneOffset.UTC).toLocalDate().minusDays(1)
                return EventTimes(date.format(first), date.format(last))
            }
            return EventTimes(formatTime(start, zone), formatTime(end, zone))
        }

        private fun formatTime(millis: Long, zone: ZoneId): String =
            dateTime.format(Instant.ofEpochMilli(millis).atZone(zone))
    }

    fun parse(start: Long?, end: Long?, allDay: Boolean, zone: ZoneId): Pair<Long, Long> {
        fun boundary(text: String, original: Long?, isEnd: Boolean): Long {
            val field = if (isEnd) "Окончание" else "Начало"
            val pattern = if (allDay) "ДД.ММ.ГГГГ" else "ДД.ММ.ГГГГ ЧЧ:ММ"
            val invalid = "$field: используйте формат $pattern"
            require(text.length == pattern.length) { invalid }
            val local = try {
                if (allDay) {
                    LocalDate.parse(text, date).atStartOfDay()
                } else {
                    LocalDateTime.parse(text, dateTime)
                }
            } catch (e: DateTimeParseException) {
                throw IllegalArgumentException(invalid, e)
            }
            require(local.year in 1..9999) { invalid }
            if (allDay) {
                val utc = if (isEnd) local.plusDays(1) else local
                return utc.toInstant(ZoneOffset.UTC).toEpochMilli()
            }

            // An unchanged minute keeps both sub-minute precision and the original overlap offset.
            if (original != null && text == formatTime(original, zone)) return original
            val offsets = zone.rules.getValidOffsets(local)
            require(offsets.isNotEmpty()) { "$field: такого времени нет из-за перевода часов" }
            require(offsets.size == 1) { "$field: это время повторяется. Выберите другое" }
            return local.toInstant(offsets.single()).toEpochMilli()
        }

        val first = boundary(from, start, isEnd = false)
        val afterLast = boundary(until, end, isEnd = true)
        require(afterLast > first) {
            if (allDay) "Дата окончания раньше даты начала" else "Окончание должно быть позже начала"
        }
        return first to afterLast
    }
}
