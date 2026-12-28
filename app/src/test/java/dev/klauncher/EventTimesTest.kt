package dev.klauncher

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EventTimesTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val losAngeles = ZoneId.of("America/Los_Angeles")

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun timedEventsUseLocalClockAndKeepPrecisionOnlyForUnchangedFields() {
        val start = ms("2024-01-01T07:45:02.123Z")
        val end = ms("2024-01-01T08:30:47.654Z")
        val fields = EventTimes.format(start, end, false, losAngeles)

        assertEquals(EventTimes("31.12.2023 23:45", "01.01.2024 00:30"), fields)
        assertEquals(start to end, fields.parse(start, end, false, losAngeles))
        assertEquals(
            ms("2024-01-01T07:50:00Z") to end,
            fields.copy(from = "31.12.2023 23:50").parse(start, end, false, losAngeles),
        )
        assertEquals(
            start to ms("2024-01-01T08:45:00Z"),
            fields.copy(until = "01.01.2024 00:45").parse(start, end, false, losAngeles),
        )
    }

    @Test
    fun allDayUsesUtcAndInclusiveLastDateEvenAcrossDst() {
        val start = ms("2024-03-09T00:00:00Z")
        val end = ms("2024-03-12T00:00:00Z")
        val fields = EventTimes.format(start, end, true, losAngeles)

        assertEquals(EventTimes("09.03.2024", "11.03.2024"), fields)
        assertEquals(start to end, fields.parse(start, end, true, losAngeles))
        val oneDay = EventTimes("29.02.2024", "29.02.2024")
        val leapDay = ms("2024-02-29T00:00:00Z")
        val march = ms("2024-03-01T00:00:00Z")
        assertEquals(leapDay to march, oneDay.parse(start, end, true, berlin))
        assertEquals(oneDay, EventTimes.format(leapDay, march, true, berlin))
    }

    @Test
    fun rejectsMalformedOrImpossibleDatesAndTimes() {
        val badDates = listOf("29.02.2023", "31.04.2024", "01.01.0000", "01.01.+02024", "1.02.2024", "2024-02-01", "")
        for (date in badDates) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                EventTimes(date, "31.12.2024").parse(0, 0, true, berlin)
            }
            assertTrue(error.message.orEmpty().startsWith("Начало:"))
        }
        for (time in listOf("24:00", "12:60", "9:00", "12:00:01", "")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                EventTimes("01.01.2024 00:00", "02.01.2024 $time").parse(0, 0, false, berlin)
            }
            assertTrue(error.message.orEmpty().startsWith("Окончание:"))
        }
    }

    @Test
    fun rejectsReversedDatesAndNonPositiveTimedDurations() {
        assertThrows(IllegalArgumentException::class.java) {
            EventTimes("01.03.2024", "29.02.2024").parse(0, 0, true, berlin)
        }
        for (end in listOf("09:59", "10:00")) {
            assertThrows(IllegalArgumentException::class.java) {
                EventTimes("01.03.2024 10:00", "01.03.2024 $end").parse(0, 0, false, berlin)
            }
        }
    }

    @Test
    fun rejectsNewTimesInsideDstGapOrOverlap() {
        val gap = EventTimes("31.03.2024 02:15", "31.03.2024 03:30")
        assertThrows(IllegalArgumentException::class.java) { gap.parse(0, 0, false, berlin) }
        val overlap = EventTimes("27.10.2024 01:45", "27.10.2024 02:30")
        assertThrows(IllegalArgumentException::class.java) { overlap.parse(0, 0, false, berlin) }
    }

    @Test
    fun preservesBothOccurrencesOfRepeatedMinuteAndRejectsEditsWithinOverlap() {
        val start = ms("2024-10-27T00:30:10.123Z")
        val end = ms("2024-10-27T01:30:05.456Z")
        val fields = EventTimes.format(start, end, false, berlin)

        assertEquals(EventTimes("27.10.2024 02:30", "27.10.2024 02:30"), fields)
        assertEquals(start to end, fields.parse(start, end, false, berlin))
        assertEquals(
            start to ms("2024-10-27T02:00:00Z"),
            fields.copy(until = "27.10.2024 03:00").parse(start, end, false, berlin),
        )
        assertThrows(IllegalArgumentException::class.java) {
            fields.copy(from = "27.10.2024 02:29").parse(start, end, false, berlin)
        }
    }
}
