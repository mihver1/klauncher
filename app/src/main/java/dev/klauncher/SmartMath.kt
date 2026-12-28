package dev.klauncher

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

internal data class MathAnswer(val value: String, val unit: String = "")

private val decimal = Regex("""(?:[0-9]*\.)?[0-9]+""")
private val conversion = Regex("""([+-]?${decimal.pattern})\s*(\S+)\s+(?:to|in|в)\s+(\S+)""")
private val phone = Regex("""\+?(?:\d{1,3}-)?(?:\(?\d{3}\)?-)?\d{3}-(?:\d{2}-\d{2}|\d{4})""")

internal fun smartMath(input: String): MathAnswer? {
    if (input.length !in 1..128) return null
    val text = input.trim().replace('−', '-').replace(',', '.')
    if (text.isEmpty() || text.first() !in "0123456789.+-(") return null
    if (text.any(Char::isLetter)) return convert(text.lowercase())
    if (phone.matches(text)) return null
    return Expression(text.replace('×', '*').replace('÷', '/')).evaluate()?.answer()
}

private fun String.amount(): BigDecimal? = if (count(Char::isDigit) <= 18) toBigDecimalOrNull() else null

private fun BigDecimal.answer(unit: String = ""): MathAnswer? {
    if (signum() == 0) return MathAnswer("0", unit)
    val wholeDigits = precision() - scale()
    if (wholeDigits !in -15..18) return null
    // Keep at least six significant digits even for tiny conversions such as bytes to TiB.
    val places = maxOf(if (unit.isEmpty()) 10 else 6, 6 - wholeDigits)
    val clean = setScale(places, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    return MathAnswer(clean.replace('.', ','), unit)
}

private class Expression(private val text: String) {
    private var index = 0
    private var operated = false

    fun evaluate(): BigDecimal? {
        val result = sum(0) ?: return null
        return result.takeIf { operated && peek() == null }
    }

    private fun peek(): Char? {
        while (index < text.length && text[index].isWhitespace()) index++
        return text.getOrNull(index)
    }

    private fun take(char: Char): Boolean {
        if (peek() != char) return false
        index++
        return true
    }

    private fun sum(depth: Int): BigDecimal? {
        var result = product(depth) ?: return null
        while (true) {
            val op = peek()
            if (op != '+' && op != '-') return result
            index++
            operated = true
            val rhs = product(depth, result) ?: return null
            result = if (op == '+') result + rhs else result - rhs
        }
    }

    private fun product(depth: Int, percentOf: BigDecimal = BigDecimal.ONE): BigDecimal? {
        var result = factor(depth, percentOf) ?: return null
        while (true) {
            val op = peek()
            if (op != '*' && op != '/') return result
            index++
            operated = true
            val rhs = factor(depth) ?: return null
            if (op == '/' && rhs.signum() == 0) return null
            result = if (op == '*') result * rhs else result.divide(rhs, MathContext.DECIMAL128)
        }
    }

    private fun factor(depth: Int, percentOf: BigDecimal = BigDecimal.ONE): BigDecimal? {
        val negative = take('-')
        if (!negative) take('+')
        val number = if (take('(')) {
            if (depth >= 16) return null
            val nested = sum(depth + 1) ?: return null
            if (!take(')')) return null
            nested
        } else {
            val literal = decimal.matchAt(text, index)?.value ?: return null
            index += literal.length
            literal.amount() ?: return null
        }
        val value = if (negative) -number else number
        if (!take('%')) return value
        operated = true
        // Only a bare percentage after + or - adjusts the subtotal: 200 + 10% = 220.
        val fraction = value.movePointLeft(2)
        return when (peek()) {
            '*', '/' -> fraction
            else -> percentOf * fraction
        }
    }
}

private data class Measure(val base: String, val symbol: String, val factor: BigDecimal, val zero: BigDecimal)

private fun convert(text: String): MathAnswer? {
    val (literal, source, target) = conversion.matchEntire(text)?.destructured ?: return null
    val amount = literal.amount() ?: return null
    val from = measures[source] ?: return null
    val to = measures[target] ?: return null
    if (from.base != to.base) return null
    val base = (amount - from.zero) * from.factor
    return (base.divide(to.factor, MathContext.DECIMAL128) + to.zero).answer(to.symbol)
}

private val measures = buildMap<String, Measure> {
    // The first alias in each language is the display symbol.
    fun add(base: String, factor: String, vararg names: String, zero: String = "0") {
        for (group in names) {
            val aliases = group.split(' ')
            val measure = Measure(base, aliases.first(), factor.toBigDecimal(), zero.toBigDecimal())
            for (alias in aliases) put(alias.lowercase(), measure)
        }
    }

    add("m", "0.001", "mm millimeter millimeters", "мм миллиметр миллиметра миллиметров")
    add("m", "0.01", "cm centimeter centimeters", "см сантиметр сантиметра сантиметров")
    add("m", "1", "m meter meters metre metres", "м метр метра метров метры")
    add("m", "1000", "km kilometer kilometers kilometre kilometres", "км километр километра километров километры")
    add("m", "0.0254", "in inch inches", "дюйм дюйма дюймов дюймы")
    add("m", "0.3048", "ft foot feet", "фут фута футов футы")
    add("m", "0.9144", "yd yard yards", "ярд ярда ярдов ярды")
    add("m", "1609.344", "mi mile miles", "мили миля миль")

    add("g", "0.001", "mg milligram milligrams", "мг миллиграмм миллиграмма миллиграммов")
    add("g", "1", "g gram grams", "г грамм грамма граммов граммы")
    add("g", "1000", "kg kilogram kilograms", "кг килограмм килограмма килограммов килограммы")
    add("g", "1000000", "t tonne tonnes", "т тонна тонны тонн")
    add("g", "453.59237", "lb lbs pound pounds", "фунт фунта фунтов фунты")
    add("g", "28.349523125", "oz ounce ounces", "унция унции унций")

    add("s", "0.001", "ms millisecond milliseconds", "мс миллисекунда миллисекунд")
    add("s", "1", "s sec second seconds", "с сек секунда секунды секунд")
    add("s", "60", "min minute minutes", "мин минута минуты минут")
    add("s", "3600", "h hr hour hours", "ч час часа часов часы")
    add("s", "86400", "d day days", "дн день дня дней дни сутки суток")
    add("s", "604800", "wk week weeks", "нед неделя недели недель")

    add("L", "0.001", "mL milliliter milliliters cm3 cm³", "мл миллилитр миллилитров см3 см³")
    add("L", "1", "L liter liters litre litres", "л литр литра литров литры")
    add("L", "1000", "m³ m3", "м³ м3")
    add("L", "3.785411784", "gal gallon gallons", "гал галлон галлона галлонов") // US liquid gallon

    // Nine times Celsius as the base keeps both Fahrenheit and Kelvin factors exact.
    add("temperature", "9", "°C c °с celsius цельсий цельсия")
    add("temperature", "5", "°F f °ф ф fahrenheit фаренгейт фаренгейта", zero = "32")
    add("temperature", "9", "K kelvin к кельвин кельвина кельвинов", zero = "273.15")

    add("B", "1", "B byte bytes", "Б байт байта байтов")
    add("B", "1000", "kB kilobyte kilobytes", "КБ килобайт килобайта килобайтов")
    add("B", "1000000", "MB megabyte megabytes", "МБ мегабайт мегабайта мегабайтов")
    add("B", "1000000000", "GB gigabyte gigabytes", "ГБ гигабайт гигабайта гигабайтов")
    add("B", "1000000000000", "TB terabyte terabytes", "ТБ терабайт терабайта терабайтов")
    add("B", "1024", "KiB", "КиБ")
    add("B", "1048576", "MiB", "МиБ")
    add("B", "1073741824", "GiB", "ГиБ")
    add("B", "1099511627776", "TiB", "ТиБ")
}
