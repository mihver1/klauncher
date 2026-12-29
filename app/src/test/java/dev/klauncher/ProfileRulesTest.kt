package dev.klauncher

import dev.klauncher.LauncherProfile.*
import java.time.DayOfWeek
import java.time.DayOfWeek.*
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ProfileRulesTest {
    private val monday = ZonedDateTime.parse("2024-01-01T00:00Z")
    private val allMonday = ProfileSchedule(setOf(MONDAY), 540, 540)

    @Test fun daytimeIncludesStartButNotEnd() {
        val schedule = ProfileSchedule(setOf(MONDAY), 540, 1080)
        val start = monday.plusHours(9)
        val end = monday.plusHours(18)
        assertFalse(schedule.matches(start.minusNanos(1)))
        assertTrue(schedule.matches(start))
        assertTrue(schedule.matches(end.minusNanos(1)))
        assertFalse(schedule.matches(end))
        assertFalse(schedule.matches(start.plusDays(1)))
    }

    @Test fun overnightUsesSelectedStartDayEvenAcrossWeekBoundary() {
        val schedule = ProfileSchedule(setOf(FRIDAY, SUNDAY), 22 * 60, 6 * 60)
        val friday = monday.plusDays(4)
        assertFalse(schedule.matches(friday.plusHours(1)))
        assertFalse(schedule.matches(friday.plusHours(22).minusNanos(1)))
        assertTrue(schedule.matches(friday.plusHours(22)))
        assertTrue(schedule.matches(friday.plusDays(1)))
        assertTrue(schedule.matches(friday.plusDays(1).plusHours(6).minusNanos(1)))
        assertFalse(schedule.matches(friday.plusDays(1).plusHours(6)))
        assertTrue(schedule.matches(monday))
        assertFalse(schedule.matches(monday.plusHours(6)))
        assertFalse(schedule.copy(end = 0).matches(monday))
    }

    @Test fun equalNonzeroTimesMeanTheSelectedCalendarDayOnly() {
        assertFalse(allMonday.matches(monday.minusNanos(1)))
        assertTrue(allMonday.matches(monday))
        assertTrue(allMonday.matches(monday.plusDays(1).minusNanos(1)))
        assertFalse(allMonday.matches(monday.plusDays(1)))
    }

    @Test fun usesLocalDayAndWallTimeIncludingBothOccurrencesOfARepeatedMinute() {
        val firstHour = ProfileSchedule(setOf(MONDAY), 0, 60)
        assertTrue(firstHour.matches(monday))
        assertFalse(firstHour.matches(monday.withZoneSameInstant(ZoneId.of("Europe/Moscow"))))
        assertFalse(allMonday.matches(monday.withZoneSameInstant(ZoneId.of("America/Los_Angeles"))))
        val overlap = ZonedDateTime.parse("2024-10-27T02:30+02:00[Europe/Berlin]")
        val sunday = ProfileSchedule(setOf(SUNDAY), 150, 151)
        assertTrue(sunday.matches(overlap))
        assertTrue(sunday.matches(overlap.withLaterOffsetAtOverlap()))
    }

    @Test fun rejectsEmptyDaysAndMinutesOutsideTheDay() {
        assertThrows(IllegalArgumentException::class.java) { allMonday.copy(days = emptySet()) }
        for (invalid in listOf(-1, 1440)) {
            assertThrows(IllegalArgumentException::class.java) { allMonday.copy(start = invalid) }
            assertThrows(IllegalArgumentException::class.java) { allMonday.copy(end = invalid) }
        }
    }

    @Test fun compactFormatIsCanonicalAndRoundTrips() {
        val midnight = ProfileSchedule(setOf(SUNDAY, MONDAY, FRIDAY), 1439, 0)
        assertEquals("157:1439:0", midnight.encode())
        for (schedule in listOf(midnight, allMonday, ProfileSchedule(DayOfWeek.values().toSet(), 0, 1439))) {
            assertEquals(schedule, ProfileSchedule.parse(schedule.encode()))
        }
    }

    @Test fun invalidPersistenceNeverActivatesASchedule() {
        assertNull(ProfileSchedule.parse(null))
        val invalid = listOf(
            "", ":0:0", "0:0:0", "8:0:0", "11:0:0", "21:0:0", "1:0", "1:0:0:0",
            "1:-1:0", "1:0:+1", "1:0:00", "1:1440:0", "1:0:1440", "1:99999999999:0",
            " 1:0:0", "1:0:0\n", "1:0:٠",
        )
        for (value in invalid) assertNull(value, ProfileSchedule.parse(value))
    }

    @Test fun labelsUseIsoWeekOrderAndPaddedLocalTimes() {
        assertEquals("Пн · весь день", allMonday.label())
        assertEquals("Каждый день · весь день", allMonday.copy(days = DayOfWeek.values().toSet()).label())
        val weekdays = setOf(MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY)
        assertEquals("Пн–Пт · 09:05–18:00", ProfileSchedule(weekdays, 545, 1080).label())
        assertEquals("Пн, Ср · 22:00–06:00", ProfileSchedule(setOf(WEDNESDAY, MONDAY), 1320, 360).label())
    }

    @Test fun audioBeatsWifiWhichBeatsScheduleEvenForLowerPriorityProfiles() {
        val rules = mapOf(
            CAR to ProfileRule(schedule = allMonday),
            WORK to ProfileRule(wifi = "Office", audio = "Headphones"),
            HOME to ProfileRule(audio = "Speaker"),
        )
        assertEquals(HOME, resolveProfile(rules, monday, "Office", setOf("Other", "Speaker")))
        assertEquals(WORK, resolveProfile(rules, monday, "Office", emptySet()))
        assertEquals(WORK, resolveProfile(rules, monday, null, setOf("Headphones")))
        assertEquals(CAR, resolveProfile(rules, monday, null, emptySet()))
        assertEquals(HOME, resolveProfile(rules, monday.plusDays(1), null, emptySet()))
    }

    @Test fun tiesUseExplicitPriorityNotMapOrEnumOrder() {
        val lowFirst = listOf(HOME, WEEKEND, WORK, CAR)
        for (rule in listOf(ProfileRule(audio = "Speaker"), ProfileRule(wifi = "Office"), ProfileRule(allMonday))) {
            val rules = lowFirst.associateWith { rule }.toMutableMap()
            for (winner in lowFirst.reversed()) {
                assertEquals(winner, resolveProfile(rules, monday, "Office", setOf("Speaker")))
                rules.remove(winner)
            }
        }
    }

    @Test fun missingOrEmptyIdentifiersNeverMatchAndNamesAreExact() {
        val rules = mapOf(
            CAR to ProfileRule(),
            WORK to ProfileRule(wifi = "", audio = ""),
            WEEKEND to ProfileRule(wifi = "Cafe ", audio = "Radio"),
        )
        assertEquals(HOME, resolveProfile(emptyMap(), monday, null, emptySet()))
        assertEquals(HOME, resolveProfile(rules, monday, null, emptySet()))
        assertEquals(HOME, resolveProfile(rules, monday, "", setOf("")))
        assertEquals(HOME, resolveProfile(rules, monday, "Cafe", setOf("radio", "Radio ")))
        assertEquals(WEEKEND, resolveProfile(rules, monday, "Cafe ", emptySet()))
        assertEquals(WEEKEND, resolveProfile(rules, monday, null, setOf("Radio")))
    }
}
