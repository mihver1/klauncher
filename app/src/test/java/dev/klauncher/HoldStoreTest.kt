package dev.klauncher

import android.content.Context
import androidx.core.content.edit
import dev.klauncher.catalog.AppCatalog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HoldStoreTest {
    private val app = RuntimeEnvironment.getApplication()
    private val catalog = AppCatalog(app)
    private fun store() = HoldStore(app, catalog)
    private val note = HoldAction(HoldKind.NOTE)
    private val mail = HoldAction(HoldKind.APP, "dev.local/dev.local.Mail")
    private val contact = HoldAction(HoldKind.DIAL, "494:private-reference")
    private val work = HoldAction(HoldKind.APP, "work:31:dev.local/dev.local.Mail")

    @Test fun all52SlotsRoundTripAndClearingOneDoesNotResurrectTheLegacyId() {
        app.getSharedPreferences("launcher_shortcuts", Context.MODE_PRIVATE).edit { putString("Z", mail.value) }
        val keys = store()
        assertEquals(mail, keys[HoldSlot('Z')])
        for (letter in 'A'..'Z') {
            keys.save(HoldSlot(letter), mail)
            keys.save(HoldSlot(letter, true), note)
        }
        assertEquals(52, store().values.size)
        assertEquals(26, catalog.bindings().size)
        val data = LauncherBackup.portable(keys.values, emptyList(), Tint.AMBER)
        assertEquals(52, data.keyCount)
        keys.save(HoldSlot('Z'), null)
        assertNull(store()[HoldSlot('Z')])
        assertEquals(note, store()[HoldSlot('Z', true)])
        LauncherBackup.read(data.encode().inputStream()).restore(app)
        assertEquals(52, store().values.size)
        store().clearApp(mail.value)
        assertEquals(26, store().values.size)
        assertTrue(store().values.values.all { it == note })
        assertTrue(catalog.bindings().isEmpty())
    }

    @Test fun personalRowsAndWorkProfileKeysStayOnTheirDeviceIncludingAcrossLegacyRestore() {
        val store = store()
        store.save(HoldSlot('A'), contact)
        store.save(HoldSlot('B'), work)
        store.save(HoldSlot('C', true), HoldAction(HoldKind.COMMAND, "job"))
        store.save(HoldSlot('D'), note)
        val rule = QuickRule("job", "Private", work.value)
        CommandStore(app).save(listOf(rule))
        val bytes = LauncherBackup.portable(store.values, listOf(rule), Tint.CORAL).encode()
        val exported = bytes.decodeToString()
        for (privateText in listOf("private-reference", "work:", "job", "Private")) assertFalse(privateText in exported)
        val original = store.values
        LauncherBackup(emptyMap(), emptyList(), Tint.MINT).restore(app)
        assertEquals(original - HoldSlot('D'), store().values)
        assertEquals(listOf(rule), CommandStore(app).load())
        LauncherBackup(mapOf('A' to mail.value), emptyList(), Tint.MINT).restore(app)
        assertEquals(mail, store()[HoldSlot('A')])
        assertEquals(work, store()[HoldSlot('B')])
    }

    @Test fun macrosAreLocalEvenWhenABackupKnowsTheExactId() {
        val macro = Macro(name = "Дневник", steps = listOf(MacroStep(MacroKind.MASK), MacroStep(MacroKind.NOTE, "Текст")))
        assertNull(MacroStore(app).save(macro))
        val keys = store()
        val local = HoldAction(HoldKind.MACRO, macro.id)
        keys.save(HoldSlot('Z', true), local)
        keys.save(HoldSlot('P'), note)
        val copy = LauncherBackup.portable(keys.local, emptyList(), Tint.MINT)
        val json = copy.encode().decodeToString()
        for (text in listOf("MACRO", macro.name, macro.id, "Текст")) assertFalse(text in json)
        assertThrows(BackupProblem::class.java) {
            LauncherBackup.read(json.replace("NOTE:", local.encoded).byteInputStream())
        }
        copy.restore(app)
        assertEquals(local, store()[HoldSlot('Z', true)])
        assertEquals(macro, MacroStore(app).items.single())
    }

    @Test fun strictPortableActionsRejectPhoneRowsProfileIdsIntentsAndSlotConflicts() {
        val values = mapOf("Shift+A" to mail.encoded, "S" to "SHORTCUT:shortcut:dev.local/id:7",
            "I" to "SETTINGS:WIFI", "E" to "EVENT:", "T" to "TIMER:15m Чай",
            "W" to "SITE:https://example.org", "C" to "COMMAND:gh")
        val backup = LauncherBackup(mapOf('A' to mail.value), QuickRule.defaults, Tint.SKY, values)
        assertEquals(backup, LauncherBackup.read(backup.encode().inputStream()))
        for ((key, text) in listOf("X" to contact.encoded, "Shift+Z" to work.encoded, "A" to "NOTE:",
            "T" to "TIMER:0s", "W" to "SITE:intent://bad", "X" to "SITE:https://x@y.example",
            "E" to "EVENT:42", "S" to "SHORTCUT:contact:3", "Shift+F" to "SETTINGS:NOTES",
            "N" to "COMMAND:missing", "M" to "SMS:1:token", "Shift+k" to "NOTE:", "Shift+F" to "bad")) {
            assertThrows(text, BackupProblem::class.java) { backup.copy(holds = values + (key to text)).encode() }
        }
        val text = backup.encode().decodeToString()
        assertThrows(BackupProblem::class.java) { LauncherBackup.read(text.replace("EVENT:", "SMS:1").byteInputStream()) }
        assertThrows(BackupProblem::class.java) { LauncherBackup.read(text.replace("\"version\":2", "\"version\":1").byteInputStream()) }
    }

    @Test fun androidShortcutsBelongToTheirExactPersonalActivityAndDisappearWithIt() {
        val pkg = app.packageName
        val main = android.content.ComponentName(pkg, "$pkg.Main")
        val alternate = android.content.ComponentName(pkg, "$pkg.Alternate")
        val personal = dev.klauncher.catalog.LaunchApp(main.flattenToString(), "Главная", pkg)
        val other = personal.copy(id = alternate.flattenToString(), label = "Вторая")
        val work = personal.copy(id = "work:8:${personal.id}", label = "Работа")
        val shortcut = android.content.pm.ShortcutInfo.Builder(app, "compose")
            .setShortLabel("Написать").setActivity(main)
            .setIntent(android.content.Intent(android.content.Intent.ACTION_VIEW)).build()
        val rows = shortcutRows(listOf(personal, other, work), listOf(shortcut, shortcut))
        assertEquals(personal, rows.single().parent)
        assertEquals("Написать", SearchIndex(listOf(personal), rows).target("shortcut:$pkg/compose")?.title)
        assertTrue(shortcutRows(listOf(other, work), listOf(shortcut)).isEmpty())
        assertTrue(shortcutRows(listOf(work), listOf(shortcut)).isEmpty())
    }

    @Test fun renamingACommandMovesItsBindingsAndDeletingItDoesNotArmAFutureRule() {
        val holds = store()
        val keys = listOf(HoldSlot('G'), HoldSlot('S', true))
        keys.forEach { holds.save(it, HoldAction(HoldKind.COMMAND, "gh")) }
        val commands = SearchCommands(app, holds) { SearchIndex() }
        val original = commands.rules.single { it.prefix == "gh" }
        commands.edit(original)
        commands.update(original.copy(prefix = "repo"))
        assertNotNull(commands.save())
        keys.forEach { assertEquals("repo", store()[it]?.value) }
        commands.edit(commands.rules.single { it.prefix == "repo" })
        commands.askDelete()
        commands.delete()
        assertTrue(store().values.isEmpty())
        assertFalse(CommandStore(app).load().any { it.prefix == "repo" || it.prefix == "gh" })
    }
}
