package dev.klauncher

import android.content.Context
import androidx.core.content.edit
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MacroTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("local_macros", Context.MODE_PRIVATE)
    private val mask = MacroStep(MacroKind.MASK)
    private val note = MacroStep(MacroKind.NOTE, "  {date} / {time} · 📝 \"чай\"  ")
    private val profile = MacroStep(MacroKind.PROFILE, "WORK")
    private val timer = MacroStep(MacroKind.TIMER, "1ч30м Фокус")
    private val reminder = MacroStep(MacroKind.REMINDER, "00:00 Полночь")
    private val work = MacroStep(MacroKind.APP, "work:7:mail/mail.Main")
    private val site = MacroStep(MacroKind.SITE, "https://example.org/path?x=1&y=2")
    private val screen = MacroStep(MacroKind.OPEN, "NOTES")
    private val morning = Macro(name = "Утро", steps = listOf(mask, note))

    @Test fun inboxTasksCanRepeatAndOpenTasksOnlyAsTheFinalDestination() {
        assertEquals(8, MacroKind.TASK.ordinal)
        assertEquals(Command.TASKS, macroScreens[8])
        val task = MacroStep(MacroKind.TASK, "Отправить отчёт {date} в {time}")
        val open = MacroStep(MacroKind.OPEN, "TASKS")
        val sequence = Macro(name = "Отчёт", steps = listOf(task, note, task, open))
        assertFalse(task.kind.terminal)
        assertNull(sequence.copy(steps = listOf(note, task)).error())
        assertNotNull(sequence.copy(steps = listOf(open, task)).error())
        val store = MacroStore(app)
        assertNull(store.save(morning))
        assertNull(store.save(sequence))
        assertEquals(setOf(morning, sequence), MacroStore(app).items.toSet())
    }

    @Test fun taskTemplatesRequireOneNonemptyLineWithinTheTitleLimit() {
        assertNull(MacroStep(MacroKind.TASK, "я".repeat(512)).error())
        reject(MacroKind.TASK, "", "   ", "я".repeat(513), "а\nб", "а\tб", "а\u2028б", "а\ud800б")
    }

    @Test fun recordsKeepTheirIdsExactTextAndOrderAcrossEditAndDeletion() {
        val first = morning.copy(steps = listOf(profile, mask, timer, reminder, note, note, timer, work))
        val draft = first.steps.toMutableList()
        val second = Macro(name = "Обед", steps = listOf(note, site))
        val store = MacroStore(app)
        assertNull(store.save(first.copy(steps = draft)))
        draft.clear()
        assertEquals(listOf(first), store.items)
        assertNull(store.save(second))
        assertEquals(setOf(first.id, second.id), prefs.all.keys)
        val restored = MacroStore(app)
        assertEquals(listOf(second, first), restored.items)
        val edited = first.copy(name = "Вечер", steps = listOf(reminder, screen))
        assertNull(restored.save(edited))
        assertNotNull(restored.save(edited.copy(steps = listOf(mask, mask))))
        assertEquals(listOf(edited, second), restored.items)
        assertEquals(restored.items, MacroStore(app).items)
        restored.remove(second.id)
        assertEquals(listOf(edited), restored.items)
        assertEquals(restored.items, MacroStore(app).items)
    }

    @Test fun namesAreUniqueIgnoringCaseAndFullStoresAllowEditsButNeverEvict() {
        val store = MacroStore(app)
        assertNull(store.save(morning))
        val extra = Macro(name = "УТРО", steps = morning.steps)
        assertNotNull(store.save(extra))
        repeat(MAX_MACROS - 1) { assertNull(store.save(Macro(name = "Шаг $it", steps = morning.steps))) }
        assertNotNull(store.save(morning.copy(name = "шаг 0")))
        assertNull(store.save(morning.copy(name = "уТРО")))
        assertNotNull(store.save(extra.copy(name = "Лишний")))
        assertEquals(MAX_MACROS, store.items.size)
        assertEquals(store.items, MacroStore(app).items)
        store.remove(morning.id)
        assertNull(store.save(extra))
        assertEquals(store.items, MacroStore(app).items)
    }

    @Test fun idsNamesAndStepsAreBoundedWithoutTruncatingOrRepairingText() {
        val longest = morning.copy(name = "Я".repeat(40), steps = List(8) { note.copy(value = "я".repeat(512)) })
        assertNull(MacroStore(app).save(longest))
        assertEquals(longest, MacroStore(app).items.single())
        assertNotNull(longest.copy(steps = longest.steps + note).error())
        assertNotNull(morning.copy(steps = listOf(note)).error())
        for (id in listOf("", "1-1-1-1-1", "fbf47419-0000-0000-0000-00000000000A", morning.id + "x"))
            assertNotNull(morning.copy(id = id).error())
        for (name in listOf("", "  ", " Утро", "Утро ", longest.name + "я")) assertNotNull(morning.copy(name = name).error())
        for (bad in listOf("\u0000", "\n", "\t", "\u061c", "\u200f", "\u2028", "\u2029", "\u202e", "\u2066", "\u2069", "\ud800", "\udfff")) {
            assertNotNull(morning.copy(name = "а${bad}б").error())
            assertNotNull(note.copy(value = "а${bad}б").error())
            assertNotNull(timer.copy(value = "1m а${bad}б").error())
        }
        reject(MacroKind.NOTE, "", "   ", "я".repeat(513))
    }

    @Test fun onlyOneProfileMaskAndFinalDestinationAreAllowed() {
        val targets = listOf(work, site, screen)
        assertEquals(targets.map { it.kind }, MacroKind.entries.filter { it.terminal })
        for (target in targets) {
            assertNull(morning.copy(steps = listOf(note, target)).error())
            assertNotNull(morning.copy(steps = listOf(target, note)).error())
            assertNotNull(morning.copy(steps = listOf(target, screen)).error())
        }
        assertNotNull(morning.copy(steps = listOf(profile, note, profile.copy(value = "HOME"))).error())
        assertNotNull(morning.copy(steps = listOf(mask, note, mask)).error())
        assertNull(morning.copy(steps = listOf(reminder, timer, reminder, timer)).error())
        for (command in macroScreens) assertNull(screen.copy(value = command.name).error())
        reject(MacroKind.OPEN, "", "SETTINGS", "BACKUP", "PROFILES", "command:HUB")
        reject(MacroKind.PROFILE, "", "work", "NEXT", "AUTO", "PICK")
        reject(MacroKind.MASK, "false", "show", " ")
    }

    @Test fun timesAreReusableAndDestinationsAreDataNotArbitraryIntents() {
        assertNull(timer.copy(value = "25м").error())
        assertNull(reminder.copy(value = "18:00 Обед").error())
        assertNull(reminder.copy(value = "15m Позвонить завтра").error())
        reject(MacroKind.TIMER, "0m", "1h 30m", "18:00 Чай", "365d1s")
        reject(MacroKind.REMINDER, "5m", "18:00", "24:00 Чай", "сегодня 18:00 Чай", " ЗАВТРА 18:00 Чай",
            "Today 18:00 Чай", " tomorrow 18:00 Чай")
        assertNull(work.copy(value = "mail/mail.Main").error())
        reject(MacroKind.APP, "", "intent://bad", "#Intent;component=mail/mail.Main;end", "command:NOTES",
            "shortcut:mail/send", "a/b/c", "work:01:a/b")
        reject(MacroKind.SITE, "example.org", "http://example.org", "HTTPS://example.org", "https://a@b.org",
            "https://example.org ", "intent://example.org", "https://example.org/%0a", "https://a.test/" + "x".repeat(2048))
    }

    private fun reject(kind: MacroKind, vararg inputs: String) {
        for (value in inputs) assertNotNull("$kind: $value", MacroStep(kind, value).error())
    }

    @Test fun reloadAlsoEnforcesCapacityAndCaseInsensitiveNames() {
        fun row(name: String) = """["$name",["NOTE","ok"],["MASK",""]]"""
        prefs.edit {
            putString(UUID.randomUUID().toString(), row("A"))
            putString(UUID.randomUUID().toString(), row("a"))
            repeat(MAX_MACROS + 1) { putString(UUID.randomUUID().toString(), row("B$it")) }
        }
        val loaded = MacroStore(app).items
        assertEquals(MAX_MACROS, loaded.size)
        assertEquals(1, loaded.count { it.name.equals("a", ignoreCase = true) })
        assertEquals(loaded, MacroStore(app).items)
    }

    @Test fun malformedRecordsNeverLoadAPrefixOrHideOtherMacros() {
        assertNull(MacroStore(app).save(morning))
        val pair = """["NOTE","ok"]"""
        val valid = """["A",$pair,$pair]"""
        val invalid = listOf(
            "{", "[]", valid.dropLast(1), valid + "[]", "[".repeat(20_000),
            """[1,$pair,$pair]""", """["A",$pair,$pair,null]""", """["A",$pair,$pair,["UNKNOWN","x"]]""",
            """["A",$pair,$pair,["MASK"]]""", """["A",$pair,$pair,["MASK","show"]]""",
            """["A",$pair,$pair,["NOTE",1]]""", """["A",$pair,$pair,["NOTE","ok","extra"]]""",
            """["A",$pair,$pair,["NOTE",{"value":"x","value":"y"}]]""",
            valid.replace("ok", "\\q"), valid.replace("ok", "\\ud800"),
            """["A",${List(9) { pair }.joinToString(",")}]""",
        )
        prefs.edit {
            putString("not-a-uuid", valid)
            putInt(UUID.randomUUID().toString(), 1)
            for (record in invalid) putString(UUID.randomUUID().toString(), record)
        }
        assertEquals(listOf(morning), MacroStore(app).items)
    }
}
