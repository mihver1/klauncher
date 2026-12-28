package dev.klauncher

import dev.klauncher.catalog.LaunchApp
import org.junit.Assert.*
import org.junit.Test

class QuickRuleTest {
    private val git = QuickRule("gh", "GitHub", url = "https://github.com/search?q={q}")
    private val link = QuickRule("repo", "Проект", url = "https://github.com/mihver1/klauncher")
    private val day = QuickRule("день", "Планы", "command:CALENDAR")
    private val rules = listOf(git, link, day)

    @Test fun onlyExactFirstTokenConsumesFollowingText() {
        assertEquals(Invocation(git, "Мой  Проект"), rules.matchCommand(" GH    Мой  Проект "))
        assertEquals(Invocation(day), rules.matchCommand("ДЕНЬ "))
        assertNull(rules.matchCommand("github hello"))
        assertNull(rules.matchCommand("g h hello"))
        assertNull(rules.matchCommand("gh:cats"))
        assertNull(rules.matchCommand("repo пароль"))
        assertNull(rules.matchCommand("день сегодня"))
        assertNull(rules.matchCommand(""))
    }

    @Test fun templateEncodesOneComponentWithoutChangingTheDestination() {
        assertEquals("https://github.com/search?q=C%2B%2B%20%26%20%D0%AF%2F%23%3F%25",
            git.link("C++ & Я/#?%"))
        assertEquals("https://x.test/a%2Fb?a=a%2Fb",
            git.copy(url = "https://x.test/{q}?a={q}").link("a/b"))
        assertEquals(link.url, link.link(""))
        assertFalse(link.takesText)
        assertNull(git.link("  "))
        assertFalse(rules.matchCommand("gh ")!!.ready)
    }

    @Test fun acceptsOnlyStaticHttpsHostsAndRejectsInvalidPrefixes() {
        val invalid = listOf("", "https://", "http://x.test", "https:///path", "javascript:alert(1)",
            "intent://x", "file:///x", "https://abc@x.test", "https://{q}.test/", "https://x.test:{q}/",
            "https://x.test?q={query}", "https://x.test:88888", "https://x.test/\nfoo")
        for (url in invalid) {
            assertNotNull(url, git.copy(url = url).error())
            assertNull(url, git.copy(url = url).link("example"))
        }
        for (prefix in listOf("", "?", "two words", "a".repeat(25))) assertNotNull(git.copy(prefix = prefix).error())
        for (prefix in listOf("я", "!", "@work", "/git", "wiki-2")) assertNull(git.copy(prefix = prefix).error())
        assertEquals(git, git.copy(prefix = " GH ", title = " GitHub ", url = " ${git.url} ").normalized())
        assertTrue(QuickRule.defaults.all { it.error() == null })
    }

    @Test fun separateAppPickingAndNormalLetterSearchFromCommands() {
        val index = SearchIndex(listOf(LaunchApp("demo/app", "Ghost", "demo")))
        assertTrue(index.find("gh", SearchTab.ALL, rules).first() is Entry.App)
        assertTrue(index.find("gh ", SearchTab.ALL, rules).single() is Entry.Quick)
        assertTrue(index.find("gh kotlin", SearchTab.ACTIONS, rules).single() is Entry.Quick)
        assertTrue(index.find("gh", SearchTab.APPS, rules).single() is Entry.App)
        assertTrue(index.find("gh kotlin", SearchTab.APPS, rules).isEmpty())
        assertTrue(index.find("?", SearchTab.APPS, rules).none { it is Entry.Quick })
        assertTrue(index.find("repo", SearchTab.ALL, rules).first() is Entry.Quick)
        assertTrue(index.find("github", SearchTab.ALL, rules).none { it is Entry.Quick })
    }

    @Test fun smartSuggestionsDoNotCaptureCommandsOrAppBinding() {
        val link = QuickRule("example.org", "Мой сайт", url = "https://example.org/home")
        val index = SearchIndex(listOf(LaunchApp("demo/app", "Example.org", "demo")))
        val shortcuts = listOf(git, link)
        assertTrue(index.find("example.org", SearchTab.ALL, shortcuts).first() is Entry.Quick)
        assertTrue(index.find("gh 1+2", SearchTab.ALL, shortcuts).single() is Entry.Quick)
        assertTrue(index.find("gh example.org", SearchTab.ACTIONS, shortcuts).single() is Entry.Quick)
        assertTrue(index.find("example.org", SearchTab.APPS, shortcuts).single() is Entry.App)
        assertTrue(index.find("example.org", SearchTab.ALL).single() is Entry.Direct)
        assertTrue(index.find("1250*1.2", SearchTab.ACTIONS).single() is Entry.Answer)
        assertTrue(index.find("1250*1.2", SearchTab.APPS).isEmpty())
        assertTrue(index.find("example.org", SearchTab.PEOPLE).isEmpty())
        assertTrue(index.standard("", SearchTab.ALL).all { it is Entry.App || it is Entry.Action })
        assertNull(index.target("smart:math"))
    }

    @Test fun discoverCommandsWithoutPassingTheFilterAsAnArgument() {
        val index = SearchIndex()
        val rows = index.find("? git", SearchTab.ALL, rules)
        assertEquals(2, rows.size)
        assertEquals(Invocation(git), (rows.first() as Entry.Quick).invocation)
        assertEquals(Command.COMMANDS, (rows.last() as Entry.Action).command)
        assertEquals(4, index.find("?", SearchTab.ACTIONS, rules).size)
    }
}
