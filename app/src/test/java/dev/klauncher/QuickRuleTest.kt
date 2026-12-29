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
        val directory = index.find("?", SearchTab.ACTIONS, rules)
        assertEquals(rules, directory.filterIsInstance<Entry.Quick>().map { it.invocation.rule })
        assertEquals(ToolKind.entries.map { it.command } + listOf(Command.BACKUP, Command.TASKS, Command.COMMANDS),
            directory.filterIsInstance<Entry.Action>().map { it.command })
    }

    @Test fun taskCaptureIsAnExplicitLocalActionNotABindableQueryOrAFileSearch() {
        val index = SearchIndex()
        val input = " ToDo   Купить  молоко.pdf  "
        val entries = index.find(input, SearchTab.ALL)
        val capture = entries.single() as Entry.TaskCommand
        assertEquals(TaskTab.ALL, capture.tab)
        assertEquals("Купить  молоко.pdf", capture.argument)
        assertNull(index.target(capture.index.id))
        assertNull(localQuery(input, emptyList(), entries, hasFolder = true))
        assertEquals(Command.TASKS, (index.target("command:TASKS") as Entry.Action).command)
        for ((key, tab) in mapOf("todo" to TaskTab.ALL, "TODAY" to TaskTab.TODAY,
                "queues" to TaskTab.QUEUES, "focus" to TaskTab.FOCUS)) {
            val row = index.find(" $key ", SearchTab.ACTIONS).first() as Entry.TaskCommand
            assertEquals(tab, row.tab)
            assertEquals("", row.argument)
            assertTrue(index.find(key, SearchTab.APPS).none { it is Entry.TaskCommand })
        }
        for (text in listOf("focus текст", "today встреча", "todoX", "queues список")) {
            assertFalse(index.find(text, SearchTab.ALL).any { it is Entry.TaskCommand })
        }
        val alias = git.copy(prefix = "todo")
        assertEquals(Invocation(alias, capture.argument),
            (index.find(input, SearchTab.ALL, listOf(alias)).single() as Entry.Quick).invocation)
        assertTrue(index.find(input, SearchTab.ALL, listOf(link.copy(prefix = "todo"))).none { it is Entry.TaskCommand })
    }

    @Test fun toolActionsRequireExplicitTokensAndRespectUserOverrides() {
        val index = SearchIndex(listOf(LaunchApp("sample/app", "Telegram", "sample")))
        fun row(text: String) = index.find(text, SearchTab.ALL, rules).firstOrNull()
        assertEquals(ToolKind.NOTE, (row(" N ") as Entry.Tool).kind)
        assertEquals("Купить  кофе", (row("n   Купить  кофе  ") as Entry.Tool).argument)
        assertEquals(ToolKind.TIMER, (row("t 1h30m") as Entry.Tool).kind)
        assertEquals(ToolKind.REMINDER, (row("напомни завтра 10:00 Встреча") as Entry.Tool).kind)
        assertEquals(ToolKind.CLIP, (row("clip") as Entry.Tool).kind)
        assertEquals(Command.BACKUP, (row("backup") as Entry.Action).command)
        assertTrue(row("te") is Entry.App)
        assertTrue(row("russian") !is Entry.Tool)
        assertTrue(row("n.example.org") is Entry.Direct)
        assertTrue(index.find("t", SearchTab.ALL).any { it is Entry.App })
        assertTrue(index.find("t", SearchTab.APPS).single() is Entry.App)
        assertTrue(index.find("r 15m Выход", SearchTab.PEOPLE).isEmpty())
        assertTrue(index.find("n купить", SearchTab.ACTIONS).single() is Entry.Tool)
        val alias = git.copy(prefix = "n")
        assertEquals(Invocation(alias, "купить"), (index.find("n купить", SearchTab.ALL, listOf(alias)).single() as Entry.Quick).invocation)
        assertFalse(index.find("n купить", SearchTab.ALL, listOf(link.copy(prefix = "n"))).any { it is Entry.Tool })
        assertTrue(index.find("t 5m", SearchTab.ACTIONS).all { index.target(it.index.id) == null })
    }

    @Test fun countdownNeverRoundsUpToAnExtraMinuteOrLosesHours() {
        assertEquals("00:00", countdown(-100))
        assertEquals("00:01", countdown(1))
        assertEquals("59:59", countdown(3599))
        assertEquals("01:00:00", countdown(3600))
        assertEquals("01:30:00", countdown(5400))
        assertEquals("8760:00:00", countdown(365L * 86_400))
    }
}
