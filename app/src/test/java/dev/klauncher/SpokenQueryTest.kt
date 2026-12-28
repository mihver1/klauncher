package dev.klauncher

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenQueryTest {
    @Test fun appsAndContactsOnlyNarrowTheSearch() {
        assertEquals(SpokenQuery("телеграм", SearchTab.APPS), spokenQuery("открой телеграм"))
        assertEquals(SpokenQuery("Google Maps", SearchTab.APPS), spokenQuery("  ЗАПУСТИ   приложение Google Maps  "))
        assertEquals(SpokenQuery("Иван", SearchTab.PEOPLE), spokenQuery("найди контакт Иван"))
        assertEquals(SpokenQuery("мама", SearchTab.PEOPLE), spokenQuery("позвони маме"))
        assertEquals(SpokenQuery("+7 999 123 4567", SearchTab.PEOPLE), spokenQuery("позвони +7 999 123 4567"))
    }

    @Test fun noteBodyIsNotParsedAsAnotherCommand() {
        assertEquals(SpokenQuery("n позвони маме", tool = ToolKind.NOTE), spokenQuery("заметка позвони маме"))
        assertEquals(SpokenQuery("n Купить  чай, кофе", tool = ToolKind.NOTE),
            spokenQuery("Запиши заметку: Купить  чай, кофе"))
    }

    @Test fun durationsProduceCanonicalTimerArguments() {
        for ((input, expected) in listOf(
            "поставь таймер на двадцать минут" to "20m",
            "запусти таймер на тридцать одну секунду" to "31s",
            "таймер на час и 15 минут Чай" to "1h15m Чай",
            "установи таймер на полчаса" to "30m",
            "таймер 45s" to "45s",
        )) assertEquals(input, SpokenQuery("t $expected", tool = ToolKind.TIMER), spokenQuery(input))
    }

    @Test fun remindersRoundTripThroughTheExistingTimeParser() {
        assertEquals(SpokenQuery("r завтра 09:00 купить хлеб", tool = ToolKind.REMINDER),
            spokenQuery("создай напоминание на завтра в девять купить хлеб"))
        val now = ZonedDateTime.parse("2025-12-31T19:30+03:00")
        for ((input, expected, at) in listOf(
            Triple("через полтора часа", "1h30m", now.plusMinutes(90)),
            Triple("мне через 5 минут", "5m", now.plusMinutes(5)),
            Triple("завтра в девять", "завтра 09:00", now.plusMinutes(810)),
            Triple("сегодня в 20:40", "сегодня 20:40", now.plusMinutes(70)),
            Triple("в двадцать один ноль пять", "21:05", now.plusMinutes(95)),
            Triple("в восемь тридцать вечера", "20:30", now.plusHours(1)),
        )) {
            val result = spokenQuery("напомни $input купить хлеб")
            assertEquals(input, SpokenQuery("r $expected купить хлеб", tool = ToolKind.REMINDER), result)
            assertEquals(input, at, parseTimeCommand(result.query.substringAfter(' '), false, now)?.at)
        }
    }

    @Test fun unknownIncompleteAndConflictingCommandsRemainLiteral() {
        for (input in listOf(
            "", "погода в Москве", "найди Иван", "как поставить таймер на пять минут", "открой",
            "открой приложение", "найди контакт", "позвони", "запиши заметку", "заметка",
            "поставь таймер на двадцать", "таймер на 0 минут", "таймер на 366 дней", "таймер на 23:30",
            "таймер на час шестьдесят минут", "таймер пять минут два часа", "таймер на час и",
            "напомни через час", "напомни завтра купить хлеб", "напомни завтра в девять",
            "напомни в 24:00 тест", "напомни в девять шестьдесят тест", "напомни в девять завтра тест",
            "напомни через час в девять тест", "напомни в девять или десять тест", "таймер на час с половиной",
            "заметка один\nдва", "заметка " + "я".repeat(505),
        )) assertEquals(input, SpokenQuery(input), spokenQuery(input))
    }
}
