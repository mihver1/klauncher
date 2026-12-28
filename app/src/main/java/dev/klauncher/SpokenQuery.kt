package dev.klauncher

import java.time.ZonedDateTime

internal data class SpokenQuery(
    val query: String,
    val tab: SearchTab = SearchTab.ALL,
    val tool: ToolKind? = null,
)

/** Translate a whole utterance into an editable search, never an action. */
internal fun spokenQuery(text: String): SpokenQuery {
    if (text.length > 512 || text.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) return SpokenQuery(text)
    return Utterance(text.trim()).parse() ?: SpokenQuery(text)
}

private val numbers = ("ноль один два три четыре пять шесть семь восемь девять десять одиннадцать " +
    "двенадцать тринадцать четырнадцать пятнадцать шестнадцать семнадцать восемнадцать девятнадцать")
    .split(' ').withIndex().associate { it.value to it.index } + mapOf(
        "одну" to 1, "одна" to 1, "две" to 2, "двадцать" to 20, "тридцать" to 30, "сорок" to 40,
        "пятьдесят" to 50, "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90,
    )
private val digitsClock = Regex("""([0-9]{1,2}):([0-9]{2})""")

// Check only the grammar here. The existing tool validates the actual local time at confirmation.
private val grammarTime = ZonedDateTime.parse("2000-01-01T00:00Z")

private class Utterance(private var rest: String) {
    // Consume only command words; preserve the spelling and spacing of the remaining name or title.
    private val word get() = rest.substringBefore(' ').lowercase()
    private fun pop() = word.also { rest = rest.substringAfter(' ', "").trimStart() }
    private fun take(vararg forms: String): Boolean {
        if (word !in forms) return false
        pop()
        return true
    }

    private fun contact(name: String) =
        if (ContactQuery.parse(name) != null) SpokenQuery(name, SearchTab.PEOPLE) else null

    fun parse(): SpokenQuery? {
        val verb = pop().removeSuffix(":")
        val tool = when {
            verb == "позвони" -> return contact(when (rest.lowercase()) {
                "маме" -> "мама"
                "папе" -> "папа"
                else -> rest
            })
            verb in listOf("найди", "покажи", "открой") && take("контакт", "контакты") -> return contact(rest)
            verb == "таймер" || verb in listOf("поставь", "установи", "запусти", "включи") && take("таймер") ->
                ToolKind.TIMER
            verb == "напомни" || verb in listOf("создай", "поставь", "добавь") && take("напоминание") ->
                ToolKind.REMINDER
            verb == "заметка" || verb in listOf("запиши", "создай", "добавь", "сделай") && take("заметку", "заметку:") ->
                ToolKind.NOTE
            verb in listOf("открой", "запусти") || verb == "найди" && word == "приложение" -> {
                take("приложение")
                return if (rest.isNotEmpty()) SpokenQuery(rest, SearchTab.APPS) else null
            }
            else -> return null
        }
        if (rest.isEmpty()) return null
        if (tool == ToolKind.NOTE) return SpokenQuery("${tool.prefix} $rest", tool = tool)

        val timer = tool == ToolKind.TIMER
        val spec = if (timer) {
            take("на")
            duration()
        } else {
            take("мне")
            if (take("через")) duration() else clock()
        } ?: return null
        // Do not turn an unfinished or conflicting time into a title.
        if (word in numbers || word in listOf("или", "в", "во", "через", "сегодня", "завтра", "послезавтра",
                "часов", "минут", "секунд", "полтора", "полторы", "полчаса") ||
            rest.startsWith("с половиной", ignoreCase = true)) return null
        val argument = "$spec $rest".trimEnd()
        if (parseTimeCommand(argument, timer, grammarTime) == null) return null
        return SpokenQuery("${tool.prefix} $argument", tool = tool)
    }

    private fun number(): Int? {
        val spoken = numbers[word]
        val value = spoken ?: word.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: return null
        pop()
        val ones = numbers[word]
        if (spoken != null && spoken >= 20 && ones != null && ones in 1..9) {
            pop()
            return spoken + ones
        }
        return value
    }

    private fun duration(): String? {
        val parts = StringBuilder()
        do {
            val part = when {
                take("полчаса") -> "30m"
                take("полтора", "полторы") -> when (pop()) {
                    "часа" -> "1h30m"
                    "минуты" -> "1m30s"
                    "дня" -> "1d12h"
                    else -> return null
                }
                word.firstOrNull()?.isDigit() == true && word.last().isLetter() -> pop()
                else -> {
                    val count = number() ?: when (word) {
                        "день", "час", "минуту", "секунду", "сутки" -> 1
                        else -> return null
                    }
                    val unit = when (pop()) {
                        "день", "дня", "дней", "сутки", "суток" -> "d"
                        "час", "часа", "часов", "ч" -> "h"
                        "минуту", "минута", "минуты", "минут", "мин" -> "m"
                        "секунду", "секунда", "секунды", "секунд", "сек" -> "s"
                        else -> return null
                    }
                    "$count$unit"
                }
            }
            parts.append(part)
        } while (take("и") || word in numbers || word.firstOrNull()?.isDigit() == true)
        return parts.toString()
    }

    private fun clock(): String? {
        val scheduled = take("на")
        val day = if (word == "сегодня" || word == "завтра") pop() + " " else ""
        if (!take("в", "во") && !scheduled && day.isEmpty() && ':' !in word) return null
        var hour: Int
        var minute: Int?
        if (':' in word) {
            val (h, m) = digitsClock.matchEntire(pop())?.destructured ?: return null
            hour = h.toInt()
            minute = m.toInt()
        } else {
            hour = if (take("час")) 1 else number() ?: return null
            take("час", "часа", "часов")
            minute = number()
            if (minute == 0 && (numbers[word] ?: 0) in 1..9) minute = number()
            if (minute != null) take("минуту", "минуты", "минут")
        }
        if (word in listOf("утра", "вечера", "дня", "ночи")) {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (pop() in listOf("дня", "вечера")) 12 else 0
        }
        return day + hour.toString().padStart(2, '0') + ":" + (minute ?: 0).toString().padStart(2, '0')
    }
}
