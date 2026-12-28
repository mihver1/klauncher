package dev.klauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartMathTest {
    private fun check(input: String, value: String, unit: String = "") {
        assertEquals(input, MathAnswer(value, unit), smartMath(input))
    }

    @Test fun arithmeticRespectsPrecedenceAndUsesDecimalValues() {
        check("1250*1.2", "1500")
        check(" 0,1 + 0.2 ", "0,3")
        check("2 + 3 × 4 − 6 ÷ 2", "11")
        check("-(2 + 3) * -4", "20")
        check("24/4/3", "2")
        check("7 - 3 - 1", "3")
        check("+.5 / (,25 - 1,25)", "-0,5")
        check("1/3", "0,3333333333")
        check("-0,0 * 10", "0")
    }

    @Test fun percentageAdjustsSubtotalOnlyAsAnAddend() {
        check("12,5%", "0,125")
        check("200 * 15%", "30")
        check("200 + 10%", "220")
        check("(150 + 50) - 10% + 5%", "189")
        check("100/25%", "400")
        check("50 + 2 * 10%", "50,2")
    }

    @Test fun conversionAcceptsRussianAndEnglishWithAndWithoutSpacesAfterValue() {
        check("10 km to mi", "6,213712", "mi")
        check("10 км в м", "10000", "м")
        check("2.5 inches in cm", "6,35", "cm")
        check("1,5кг в граммы", "1500", "г")
        check("16 oz to lb", "1", "lb")
        check("90 минут в ч", "1,5", "ч")
        check("1 L to mL", "1000", "mL")
        check("1м³ в л", "1000", "л")
    }

    @Test fun temperatureUsesOffsetsAndRatios() {
        check("72 f to c", "22,222222", "°C")
        check("−40°C в °F", "-40", "°F")
        check("32°F to K", "273,15", "K")
        check("273,15 K to °С", "0", "°C")
    }

    @Test fun dataUnitsDistinguishDecimalAndBinaryPrefixes() {
        check("1.5 gb to mb", "1500", "MB")
        check("1,5 ГиБ в МиБ", "1536", "МиБ")
        check("1 MiB to B", "1048576", "B")
        check("1 byte to TB", "0,000000000001", "TB")
    }

    @Test fun unrelatedSearchesAndPhonesAreNotExpressions() {
        for (text in listOf("", "1250", "-1,5", "(+42)", "2ГИС", "C++", "1+2 notes", "https://1.2/3",
            "192.168.0.1", "+79991234567", "+7 (999) 123-45-67", "+7-999-123-45-67", "555-1212", "123-45-67")) {
            assertNull(text, smartMath(text))
        }
    }

    @Test fun malformedIncompleteOrUnboundedInputHasNoResult() {
        for (text in listOf("1+", "*2", "1//2", "1 2+3", "1..2+3", "1,2.3-4", "2+3.", "2(3+4)", "()",
            "(2+3", "2+3)", "5%%", "2%3", "5/(4-4)", "1e20+1", "1 kg to", "1 kg to h", "1 km в xyz",
            "1 km to m now", "2+".repeat(100) + "1", "(".repeat(17) + "2+3" + ")".repeat(17),
            "9".repeat(30) + "+1", "999999999999999999 * 10", "0.0000000001 * 0.0000000001")) {
            assertNull(text, smartMath(text))
        }
    }
}
