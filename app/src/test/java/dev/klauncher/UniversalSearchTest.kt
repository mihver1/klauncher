package dev.klauncher

import dev.klauncher.catalog.LaunchApp
import org.junit.Assert.*
import org.junit.Test

class UniversalSearchTest {
    private val index = SearchIndex()
    private fun query(text: String, folder: Boolean = false, rules: List<QuickRule> = emptyList()) =
        localQuery(text, rules, index.find(text, SearchTab.ALL, rules), folder)

    @Test fun termsAreLocalCaseInsensitiveAndRequireEveryWord() {
        val words = checkNotNull(query("   билЕТ    АРТЁМ билет  ")).terms
        assertEquals(listOf("билет", "артем"), words)
        assertTrue(matchesUniversal("Артём: нужен БИЛЕТ", words))
        assertFalse(matchesUniversal("Билет на самолёт", words))
        assertFalse(matchesUniversal("Пустой", emptyList()))
        for (text in listOf("", "  ", "д", "?", "7!", "!!!", "я".repeat(129))) assertNull(text, query(text))
    }

    @Test fun directActionsToolsAndQuickArgumentsDoNotReachLocalSources() {
        val rules = QuickRule.defaults + QuickRule("поиск", "Почта", QuickRule.SHARE)
        for (text in listOf("n врач", "r 1h врач", "напомни врач", "t 5m врач", "clip врач", "? врач",
            "поиск врач", "gh врач.pdf", "1234567890", "https://example.org/тест.pdf", "a@b.pdf",
            "1+2", "8 км в м")) assertNull(text, query(text, true, rules))
    }

    @Test fun filenamesAndAliasesAreUnambiguous() {
        assertNull(query("отчёт.pdf"))
        assertEquals(LocalQuery(listOf("отчет.pdf"), true), query("отчёт.pdf", true))
        assertEquals(LocalQuery(listOf("отчет.pdf"), true), query("файл отчёт.pdf"))
        assertEquals(LocalQuery(listOf("проба", "два"), true), query("FILE проба два"))
        assertFalse(checkNotNull(query("files ")).ready)
        assertNull(query("file договор", true, listOf(QuickRule("file", "Другое", QuickRule.SHARE))))
    }

    @Test fun eachSourceGetsAFirstRoundBeforeTheNextMatchAndCatalogNeverLosesRows() {
        val apps = List(12) { Entry.App(LaunchApp("app$it", "Команда $it", "test.app$it")) }
        val notes = List(5) { Entry.Local(LocalHit.Note(SavedText(text = "Встреча $it"), listOf("встреча"))) }
        val event = Entry.Local(LocalHit.Event(Meeting(123, 0, "Встреча", false, 60000, 1)))
        val reminder = Entry.Local(LocalHit.Reminder(ToolAlarm("abc", "Встреча", 1000, false)))
        val merged = mergeSearchResults(apps, emptyList(), notes + reminder + event)
        assertEquals(listOf(apps[0], event, notes[0], reminder, apps[1]), merged.take(5))
        assertEquals(apps, merged.filterIsInstance<Entry.App>())
        assertEquals(19, merged.distinctBy { it.index.id }.size)
        assertEquals(notes, mergeSearchResults(emptyList(), emptyList(), notes))
    }

    @Test fun longNotePreviewShowsTheMatchingPortionNotJustTheOpening() {
        val note = SavedText(text = "Вступление ".repeat(40) + "\n\nКупить билеты в театр")
        val snippet = LocalHit.Note(note, listOf("билет")).label
        assertTrue(snippet.contains("Купить билеты"))
        assertFalse(snippet.contains('\n'))
    }
}
