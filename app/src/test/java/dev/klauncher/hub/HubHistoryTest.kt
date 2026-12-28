package dev.klauncher.hub

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HubHistoryTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = HubHistory(app)
    private val prefs = app.getSharedPreferences("hub_history", Context.MODE_PRIVATE)
    private val day = 86_400_000L
    private val now = 100L * day
    private val item = HubItem("private-tag", "org.chat", "Чат", "Ира", "Привет", now, true, true, true)

    @Test fun offIsDefaultAndOptInNeverBackfillsOrPersistsLiveHandles() {
        assertEquals(HubRetention.OFF, store.retention)
        assertTrue(store.record(listOf(item), now).isEmpty())
        assertTrue(prefs.all.isEmpty())
        store.select(HubRetention.WEEK, now)
        val listener = HubHistory(app)
        val posted = item.copy(time = now + 2)
        listener.record(listOf(item, posted), now + 2)
        listener.record(listOf(posted), now + 3)
        assertEquals(posted.body, store.read(now + 4).single().body)
        assertFalse(prefs.all.toString().contains(item.key))
        assertFalse(prefs.all.toString().contains(item.packageName))
        store.clear(now + 5)
        assertTrue(listener.record(listOf(posted), now + 6).isEmpty())
        assertEquals(HubRetention.WEEK, listener.retention)
        assertEquals(1, listener.record(listOf(item.copy(time = now + 7)), now + 8).size)
        store.select(HubRetention.OFF, now + 9)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun newestHundredOnlyWithBoundedPreviewsAndReadTimeExpiry() {
        store.select(HubRetention.DAY, now - 500)
        val many = (0..150).map { item.copy(time = now - it, body = "a".repeat(1000)) }
        val result = store.record(many, now)
        assertEquals(HISTORY_LIMIT, result.size)
        assertEquals(now, result.first().time)
        assertEquals(now - HISTORY_LIMIT + 1, result.last().time)
        assertEquals(512, result.first().body.length)
        assertEquals(HISTORY_LIMIT, prefs.all.keys.count { it.startsWith("row:") })
        assertTrue(store.read(now + day).isEmpty())
        assertFalse(prefs.all.keys.any { it.startsWith("row:") })
    }

    @Test fun otherProfilesNeverEnterPersonalHistory() {
        val me = android.os.Process.myUserHandle().hashCode()
        store.select(HubRetention.DAY, now - 100)
        store.record(listOf(item.copy(profile = me + 1, body = "Чужой профиль"), item.copy(profile = me)), now)
        assertEquals(item.body, store.read(now).single().body)
        assertFalse(prefs.all.toString().contains("Чужой профиль"))
    }

    @Test fun shorteningThenExtendingRetentionDoesNotReviveExpiredActiveItems() {
        store.select(HubRetention.MONTH, now - day)
        store.record(listOf(item), now)
        store.select(HubRetention.DAY, now + 2 * day)
        assertTrue(store.read(now + 2 * day).isEmpty())
        store.select(HubRetention.WEEK, now + 2 * day)
        assertTrue(store.record(listOf(item), now + 2 * day).isEmpty())
    }
}
