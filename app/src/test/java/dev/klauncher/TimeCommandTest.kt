package dev.klauncher

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimeCommandTest {
    private val now = ZonedDateTime.parse("2024-12-31T18:30:00+03:00[Europe/Moscow]")

    private fun reminder(input: String, at: ZonedDateTime = now) = parseTimeCommand(input, timer = false, now = at)
    private fun timer(input: String, at: ZonedDateTime = now) = parseTimeCommand(input, timer = true, now = at)

    @Test fun relativeCommandsKeepElapsedPrecisionAndTitle() {
        val start = now.plusSeconds(17).plusNanos(123_000_000)
        assertEquals(
            TimeCommand("Позвонить  клиенту", start.plusMinutes(15), 900),
            reminder("  15m   Позвонить  клиенту  ", start),
        )
        assertEquals(TimeCommand("Чай", now.plusSeconds(10), 10), timer("10s Чай"))
        assertEquals(TimeCommand("Таймер", now.plusMinutes(5), 300), timer("5m   "))
        assertEquals("2 билета", reminder("1ч 2 билета")?.title)
    }

    @Test fun acceptsCompactEnglishAndRussianDurations() {
        for ((input, seconds) in listOf(
            "1s" to 1L, "15мин" to 900L, "1ч30м" to 5_400L, "1h30m" to 5_400L, "90m" to 5_400L,
            "1Ч05МИН10СЕК" to 3_910L, "1d" to 86_400L, "1д23ч59м59с" to 172_799L,
            "365d" to 31_536_000L, "31536000s" to 31_536_000L,
        )) {
            assertEquals(input, TimeCommand("Таймер", now.plusSeconds(seconds), seconds), timer(input))
        }
    }

    @Test fun bareClockMeansTheNextStrictlyFutureMinute() {
        val order = TimeCommand("Забрать заказ", now)
        assertEquals(order, reminder("18:30 Забрать заказ", now.minusNanos(1)))
        assertEquals(order.copy(at = now.plusDays(1)), reminder("18:30 Забрать заказ"))
        assertEquals(now.plusMinutes(1), reminder("18:31 Тест", now.plusSeconds(30))?.at)
        assertEquals(now.plusMinutes(330), reminder("00:00 Новый год")?.at)
    }

    @Test fun explicitDaysNeverRollForwardWhenLate() {
        for (day in listOf("сегодня", "Today")) {
            assertEquals(now.plusMinutes(10), reminder("$day 18:40 Тест")?.at)
            assertNull(reminder("$day 18:30 Тест"))
            assertNull(reminder("$day 9:00 Тест"))
        }
        for (day in listOf("ЗАВТРА", "tomorrow")) {
            assertEquals(TimeCommand("Совещание", now.plusHours(15).plusMinutes(30)), reminder("$day  10:00 Совещание"))
            assertEquals(now.plusHours(14).plusMinutes(30), reminder("$day 9:00 Тест")?.at)
        }
    }

    @Test fun remindersNeedTextAndTimersOnlyAcceptDurations() {
        for (text in listOf("5m", "15мин   ", "18:30", "завтра 10:00  ")) assertNull(text, reminder(text))
        for (text in listOf("18:30", "18:30 Ужин", "tomorrow 10:00 Чай", "сегодня 1ч Чай")) assertNull(text, timer(text))
    }

    @Test fun rejectsMalformedDuplicateOutOfOrderAndOutOfRangeTimes() {
        for (text in listOf(
            "", " ", "t 5m", "r 5m", "1", "-5m", "+1m", "1.5h", "1,5ч", "0m", "1h0m", "1h30", "15mx", "1ms",
            "5mЧай", "1h 30m", "1h 10:00", "2m3мин", "1ч1h", "2s1m", "1м2ч", "1d24h", "1h60m", "1m60s",
            "365d1s", "31536001s", "9223372036854775807d", "9".repeat(500) + "s",
            "24:00", "12:60", "001:00", "12:5", "-1:30", "12:00:00", "10:00Чай", "завтра", "today 5m",
        )) {
            assertNull(text, timer(text))
            assertNull(text, reminder("$text Тест"))
        }
    }

    @Test fun boundsInputAndHandlesCalendarOverflow() {
        val longest = "Я".repeat(509)
        assertEquals(longest, reminder("1s $longest")?.title)
        assertNull(reminder("1s ${longest}Я"))
        assertNull(reminder("1s один\nдва"))
        assertNull(timer("1s \u0000"))
        val last = ZonedDateTime.of(LocalDateTime.MAX, ZoneOffset.UTC)
        assertNull(timer("1s", last))
        assertNull(reminder("завтра 12:00 Тест", last))
    }

    @Test fun daylightSavingGapIsNotSilentlyShiftedAndDaysAreElapsedTime() {
        val start = ZonedDateTime.parse("2024-03-30T12:00+01:00[Europe/Berlin]")
        assertNull(reminder("завтра 02:30 Тест", start))
        assertNull(reminder("02:30 Тест", start.plusHours(13)))
        assertEquals(start.plusHours(23), reminder("tomorrow 12:00 Тест", start)?.at)
        assertEquals(start.plusHours(24), timer("1d", start)?.at)
    }

    @Test fun repeatedClockUsesEarliestOccurrenceStillInTheFuture() {
        val first = ZonedDateTime.parse("2024-10-27T02:30+02:00[Europe/Berlin]")
        val second = first.plusHours(1)
        assertEquals(first, reminder("02:30 Тест", first.minusMinutes(5))?.at)
        assertEquals(second, reminder("02:30 Тест", first.plusMinutes(5))?.at)
        assertNull(reminder("сегодня 02:30 Тест", second))
        assertEquals(second.plusDays(1), reminder("02:30 Тест", second)?.at)
    }
}
