package dev.klauncher.catalog

import org.junit.Assert.assertEquals
import org.junit.Test

class AppSearchTest {
    private fun matches(query: String, vararg labels: String): List<String> {
        val apps = labels.mapIndexed { index, label ->
            LaunchApp("pkg$index/pkg$index.Main", label, "pkg$index")
        }
        return AppSearch.find(apps, query).map { it.label }
    }

    @Test fun blankQueryKeepsTheEntireCatalogInOrder() {
        val labels = listOf("Часы", "Maps", "Maps")
        assertEquals(labels, matches("", *labels.toTypedArray()))
        assertEquals(labels, matches("  \t ", *labels.toTypedArray()))
    }

    @Test fun ranksExactPrefixWordInitialsAndSubstringInOrder() {
        assertEquals(
            listOf("Tel", "Telegram", "Telegram X", "Phone Tel Dialer", "Tea Express Link", "Hotel"),
            matches("TEL", "Hotel", "Tea Express Link", "Phone Tel Dialer", "Telegram X", "Tel", "Telegram", "Mail"),
        )
    }

    @Test fun identicalLabelsAreOrderedByComponentNotInputOrder() {
        val first = LaunchApp("maps/maps.A", "Maps", "maps")
        val second = LaunchApp("maps/maps.B", "Maps", "maps")
        assertEquals(listOf(first, second), AppSearch.find(listOf(second, first), "map"))
    }

    @Test fun recognizesWrongLayoutInBothDirectionsBeforeStrippingPunctuation() {
        assertEquals(listOf("Telegram"), matches("еуд", "Telegram", "Камера"))
        assertEquals(listOf("Телефон"), matches("NTKT", "Карты", "Телефон"))
        assertEquals(listOf("Журнал"), matches(";ehyfk", "Журнал", "Браузер"))
    }

    @Test fun originalSpellingWinsAmongEquallyGoodTransliterations() {
        assertEquals(listOf("Telegram", "Телеграм"), matches("TeLeGram", "Телеграм", "Telegram"))
        assertEquals(listOf("Телеграм", "Telegram"), matches("ТЕЛЕГРАМ", "Telegram", "Телеграм"))
        assertEquals(listOf("Яндекс.Музыка"), matches("yandex", "Яндекс.Музыка", "Почта"))
    }

    @Test fun handlesWordSeparatorsAccentsAndDigits() {
        assertEquals(listOf("Google Play — Movies"), matches("  goo gle.pLaY-Mov  ", "Google Pay", "Google Play — Movies"))
        assertEquals(listOf("2ГИС"), matches("2 гис", "2ГИС", "Погода"))
        assertEquals(listOf("Кошелёк"), matches("кошелек", "Кошелёк", "Такси"))
    }

    @Test fun fuzzySubsequenceDoesNotOutrankASubstring() {
        assertEquals(listOf("App TLGR", "Telegram"), matches("tlgr", "Telegram", "App TLGR", "Team"))
    }

    @Test fun missesAndEmptyNormalizedTermsDoNotMatchEverything() {
        assertEquals(emptyList<String>(), matches("zzz", "Камера", "Notes"))
        assertEquals(emptyList<String>(), matches("---", "Камера", "Notes"))
    }
}
