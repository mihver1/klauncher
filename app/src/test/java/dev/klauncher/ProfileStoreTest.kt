package dev.klauncher

import android.content.Context
import androidx.core.content.edit
import dev.klauncher.LauncherProfile.*
import dev.klauncher.catalog.AppCatalog
import java.time.DayOfWeek
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileStoreTest {
    private val app = RuntimeEnvironment.getApplication()
    private fun holds(owner: LauncherProfile) = HoldStore(app, AppCatalog(app), owner)
    private val lower = HoldSlot('H')
    private val upper = HoldSlot('H', true)
    private val note = HoldAction(HoldKind.NOTE)
    private val change = HoldAction(HoldKind.PROFILE, "NEXT")
    private val mail = HoldAction(HoldKind.APP, "dev.local/dev.local.Mail")

    @Test fun homeUsesOriginalAssignmentsWhileOtherProfilesAndSharedKeysStayIndependent() {
        app.getSharedPreferences("launcher_shortcuts", Context.MODE_PRIVATE).edit { putString("H", mail.value) }
        val profile = ProfileStore(app)
        assertEquals(HOME, profile.active)
        assertFalse(profile.automatic)
        assertFalse(profile.configured)
        val keys = holds(HOME)
        assertEquals(mail, keys[lower])
        keys.save(upper, note)
        keys.activate(WORK)
        assertTrue(keys.values.isEmpty())
        keys.save(lower, note)
        keys.save(upper, mail)
        keys.save(lower, change)
        assertEquals(mail, keys[upper])
        for (owner in LauncherProfile.entries) assertEquals(change, holds(owner)[lower])
        assertThrows(IllegalArgumentException::class.java) { keys.save(lower, mail) }
        assertThrows(IllegalArgumentException::class.java) { keys.save(upper, change.copy(value = "INVALID")) }
        holds(CAR).save(lower, null)
        assertEquals(mapOf(lower to note, upper to mail), holds(WORK).values)
        assertEquals(mapOf(lower to mail, upper to note), holds(HOME).values)
        assertTrue(holds(CAR).values.isEmpty())
        assertTrue(holds(WEEKEND).values.isEmpty())
    }

    @Test fun sharedCommandChangesReachBothLayersOfInactiveAndCoveredSlots() {
        val command = HoldAction(HoldKind.COMMAND, "gh")
        for (profile in LauncherProfile.entries) {
            val keys = holds(profile)
            keys.save(lower, command)
            keys.save(upper, command)
        }
        val keys = holds(WORK)
        keys.save(lower, change)
        val renamed = QuickRule.defaults.single { it.prefix == "gh" }.copy(prefix = "git")
        keys.updateCommand("gh", "git", listOf(renamed))
        for (profile in LauncherProfile.entries) {
            assertTrue(holds(profile).local.values.all { it.value == "git" })
            assertEquals(change, holds(profile)[lower])
        }
        keys.updateCommand("git", null, emptyList())
        keys.save(lower, null)
        for (profile in LauncherProfile.entries) assertTrue(holds(profile).values.isEmpty())
    }

    @Test fun activeOnlyRestoreKeepsHiddenAssignmentsButDoesNotRearmOtherProfilesWithImportedCommands() {
        val work = holds(WORK)
        work.save(lower, mail)
        work.save(upper, note)
        holds(HOME).save(lower, HoldAction(HoldKind.COMMAND, "gh"))
        holds(HOME).save(upper, mail)
        work.save(lower, change)
        val exported = LauncherBackup.portable(work.local, QuickRule.defaults, Tint.LIME)
        assertFalse("PROFILE:" in exported.encode().decodeToString())
        assertEquals(2, exported.keyCount)
        assertThrows(BackupProblem::class.java) { exported.copy(holds = mapOf("K" to "PROFILE:WORK")).encode() }
        val imported = LauncherBackup(mapOf('H' to "org.alt/org.alt.Mail"), listOf(QuickRule("gh", "Hub", "command:HUB")), Tint.SKY)
        LauncherBackup.read(imported.encode().inputStream()).restore(app, WORK)
        assertEquals(change, holds(WORK)[lower])
        assertEquals(change, holds(HOME)[lower])
        assertNull(holds(WORK)[upper])
        holds(CAR).save(lower, null)
        assertEquals("org.alt/org.alt.Mail", holds(WORK)[lower]?.value)
        assertNull(holds(HOME)[lower])
        assertEquals(mail, holds(HOME)[upper])
    }

    @Test fun firstUseRespectsHiddenHomeBlocksWithoutCopyingThePersonalNoteOrLinkingResets() {
        val prefs = app.getSharedPreferences("home_layout", Context.MODE_PRIVATE)
        prefs.edit { putString("hidden", "CALENDAR"); putString("note", "personal"); putString("order", "HUB,ALARM") }
        fun layout(owner: LauncherProfile) = HomeLayout(app, owner) { emptyList() }
        val work = layout(WORK)
        assertFalse(work.enabled(HomeBlock.CALENDAR))
        assertEquals(HomeBlock.HUB, work.blocks.first())
        assertNull(work.noteId)
        work.choose(0)
        assertTrue(layout(HOME).enabled(HomeBlock.HUB))
        assertFalse(layout(WORK).enabled(HomeBlock.HUB))
        work.key('R')
        assertTrue(layout(WORK).enabled(HomeBlock.CALENDAR))
        assertFalse(layout(HOME).enabled(HomeBlock.CALENDAR))
        assertEquals("personal", layout(HOME).noteId)
    }

    @Test fun rulesPersistOnlyLocalFingerprintsAndDeletingLastRuleDisablesAutomation() {
        val store = ProfileStore(app)
        val ssid = "Secret office 5G"
        val address = "00:11:22:33:44:55"
        val wifi = store.token("wifi", ssid)
        val audio = store.token("audio", address)
        assertNotEquals(wifi, store.token("audio", ssid))
        val rule = ProfileRule(ProfileSchedule(setOf(DayOfWeek.SUNDAY), 1380, 240), wifi, audio)
        store.save(CAR, rule)
        store.filter(CAR, ProfileInbox.FAVORITES)
        store.select(CAR, true)
        val restored = ProfileStore(app)
        assertTrue(restored.automatic)
        assertEquals(CAR, restored.active)
        assertEquals(ProfileInbox.FAVORITES, restored.filters[CAR])
        assertEquals(ProfileInbox.ALL, restored.filters[HOME])
        assertEquals(rule.copy(wifi = wifi.takeIf { BuildConfig.WEATHER_ENABLED }), restored.rules[CAR])
        assertEquals(audio, restored.token("audio", address))
        val saved = app.getSharedPreferences("launcher_profiles", Context.MODE_PRIVATE).all.toString()
        assertFalse(ssid in saved || address in saved)
        restored.save(CAR, ProfileRule())
        assertFalse(ProfileStore(app).automatic)
        assertFalse(ProfileStore(app).configured)
        assertEquals(CAR, ProfileStore(app).active)
    }
}
