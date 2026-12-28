package dev.klauncher

import android.content.Context
import androidx.core.content.edit
import dev.klauncher.catalog.AppCatalog
import dev.klauncher.catalog.LaunchApp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LauncherBackupTest {
    private val app = RuntimeEnvironment.getApplication()
    private fun prefs(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val rule = """{"prefix":"go","title":"Docs","target":"web","url":"https://docs.example.org/?q={q}"}"""
    private val json = """{"format":"dev.klauncher","version":1,"bindings":{"Z":"demo/demo.Main"},"rules":[$rule],"tint":"MINT"}"""
    private fun read(text: String) = LauncherBackup.read(text.byteInputStream())

    @Test fun roundTripIncludesOnlyTheAllowlistAndPreservesOrderAndOpaqueCatalogIds() {
        val ids = ('A'..'Z').associateWith { "org.example/org.example.Screen$it" }
        val rules = listOf(
            QuickRule("я", "Поиск 🗺", url = "https://example.org/{q}?lang=ru"),
            QuickRule("s", "Отправить", QuickRule.SHARE),
            QuickRule("d", "Набрать", QuickRule.DIAL),
            QuickRule("app", "Карты", ids.getValue('M')),
            QuickRule("cal", "День", "command:CALENDAR"),
            QuickRule("short", "Страница", "shortcut:org.example/https://example.org/path:42"),
        )
        val expected = LauncherBackup(ids, rules, Tint.LILAC)
        val bytes = expected.encode()
        val doc = JSONObject(bytes.decodeToString())
        assertEquals(setOf("format", "version", "bindings", "rules", "tint"), doc.keys().asSequence().toSet())
        assertEquals(1, doc.getInt("version"))
        assertEquals(expected, LauncherBackup.read(bytes.inputStream()))
    }

    @Test fun malformedOrExtraValuesAreNotCoercedDroppedOrMerged() {
        val invalid = listOf(
            "", "[]", "{}", json.dropLast(1), json + "{}", "/* comment */$json",
            json.replace("dev.klauncher", "other"), json.replace("version\":1", "version\":2"),
            json.replace("version\":1", "version\":\"1\""), json.replace("MINT", "GREEN"),
            json.replace("\"rules\"", "\"notes\""), json.replace("{", "{\"auto\":true,"),
            json.replace("\"Z\"", "\"AА\""), json.replace("\"Z\"", "\"z\""),
            json.replace("\"Z\"", "\"Z\":\"other/Main\",\"Z\""),
            json.replace("\"Docs\"", "true"), json.replace("Docs", "\\Docs"), json.replace("Docs", "\\ud800"),
            json.replace("Docs", "D\no"), json.replace("Docs", "a".repeat(61)), json.replace("go", "bad prefix"),
            json.replace(rule, "$rule,$rule"), json.replace(rule, "null"),
            json.replace("demo/demo.Main", "intent://other/#Intent;end"), json.replace("web", "dial"),
            json.replace("https://docs.example.org", "http://docs.example.org"),
            json.replace("https://docs.example.org", "javascript:alert(1)"),
            json.replace("docs.example.org", "user:pass@example.org"), json.replace("docs.example.org", "{q}.evil"),
        )
        for (text in invalid) assertThrows(text, BackupProblem::class.java) { read(text) }
        for (target in listOf("intent://bad", "https://example.org", "command:UNKNOWN", "smart:math",
            "person:42", "shortcut:/empty", "shortcut:pkg/id\\n", "a/b/c")) {
            val value = json.replace("web", target).replace("https://docs.example.org/?q={q}", "")
            assertThrows(target, BackupProblem::class.java) { read(value) }
        }
    }

    @Test fun sizeAndEncodingAreCheckedBeforeAnyWriteAndReadIsBounded() {
        val max = LauncherBackup.MAX_BYTES
        assertEquals(read(json), read(json.padEnd(max)))
        val over = json.padEnd(max + 5).byteInputStream()
        assertThrows(BackupProblem::class.java) { LauncherBackup.read(over) }
        assertEquals(4, over.available())
        val bytes = json.encodeToByteArray().apply { this[json.indexOf("Docs")] = 0xff.toByte() }
        assertThrows(BackupProblem::class.java) { LauncherBackup.read(bytes.inputStream()) }
        val many = List(257) { QuickRule("d$it", "Телефон", QuickRule.DIAL) }
        assertThrows(BackupProblem::class.java) { read(json).copy(rules = many).encode() }
        assertThrows(BackupProblem::class.java) { read(json.replace("[$rule]", rulesJson(many).toString())) }
        val large = List(160) { QuickRule("s$it", "Сайт", url = "https://example.org/" + "a".repeat(1900)) }
        assertThrows(BackupProblem::class.java) { read(json).copy(rules = large).encode() }
    }

    @Test fun upgradeKeepsLegacyValuesAndDoesNotResurrectDeletedBindingsOrCommands() {
        prefs("launcher_shortcuts").edit { putString("A", "app/app.Main"); putString("Z", "demo/demo.Main") }
        prefs("search_commands").edit { putString("rules", "[$rule]") }
        val catalog = AppCatalog(app)
        assertEquals(mapOf('A' to "app/app.Main", 'Z' to "demo/demo.Main"), catalog.bindings())
        assertEquals(read(json).rules, CommandStore(app).load())
        catalog.bind('A', null)
        assertEquals(mapOf('Z' to "demo/demo.Main"), AppCatalog(app).bindings())
        catalog.bind('Z', null)
        CommandStore(app).save(emptyList())
        assertTrue(AppCatalog(app).bindings().isEmpty())
        assertTrue(CommandStore(app).load().isEmpty())
        catalog.bind('m', LaunchApp("maps/maps.A", "Maps", "maps"))
        assertEquals(mapOf('M' to "maps/maps.A"), AppCatalog(app).bindings())
    }

    @Test fun replacementIsAllOrNothingAndAnEmptyBackupIsNotFirstUse() {
        val dashboard = prefs("dashboard")
        dashboard.edit { putStringSet("calendars", setOf("77")); putString("tint", "ROSE") }
        prefs("launcher_shortcuts").edit { putString("A", "app/app.Main") }
        prefs("search_commands").edit { putString("rules", "[]") }
        assertTrue(CommandStore(app).load().isEmpty())
        val previous = dashboard.all
        val badLastRule = rule.replace("go", "x").replace("https:", "file:")
        assertThrows(BackupProblem::class.java) { read(json.replace(rule, "$rule,$badLastRule")).restore(app) }
        assertEquals(previous, dashboard.all)
        val expected = read(json)
        expected.restore(app)
        assertEquals(expected.rules, CommandStore(app).load())
        assertEquals(expected.bindings, AppCatalog(app).bindings())
        assertEquals("MINT", dashboard.getString("tint", null))
        val empty = LauncherBackup(emptyMap(), emptyList(), Tint.SKY)
        LauncherBackup.read(empty.encode().inputStream()).restore(app)
        assertTrue(CommandStore(app).load().isEmpty())
        assertTrue(AppCatalog(app).bindings().isEmpty())
        assertEquals("SKY", dashboard.getString("tint", null))
        assertEquals(setOf("77"), dashboard.getStringSet("calendars", null))
    }
}
