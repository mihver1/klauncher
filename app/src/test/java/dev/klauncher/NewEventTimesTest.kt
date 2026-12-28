package dev.klauncher

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NewEventTimesTest {
    private val zone = ZoneId.of("Europe/Berlin")

    @Test fun prefillUsesSelectedDayAndRoundsTodayForwardEvenAcrossMidnight() {
        val now = ZonedDateTime.of(2026, 12, 31, 23, 58, 37, 0, zone)
        assertEquals(EventTimes("01.01.2027 00:00", "01.01.2027 01:00"), EventTimes.forNew(now.toLocalDate(), now))
        assertEquals(EventTimes("01.01.2027 09:00", "01.01.2027 10:00"),
            EventTimes.forNew(now.toLocalDate().plusDays(1), now))
    }

    @Test fun newEventHasNoOriginalOffsetAndDefaultsNeverLandInAGapOrOverlap() {
        for (day in listOf("2024-03-31", "2024-10-27")) {
            val now = LocalDate.parse(day).atTime(1, 44, 30).atZone(zone)
            val times = EventTimes.forNew(now.toLocalDate(), now)
            val (start, end) = times.parse(null, null, false, zone)
            assertEquals(3_600_000L, end - start)
            val invalid = times.copy(from = "${times.from.substringBefore(' ')} 02:15")
            assertThrows(IllegalArgumentException::class.java) { invalid.parse(null, null, false, zone) }
        }
    }
}
