package dev.klauncher.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubStateTest {
    @Test fun connectedEmptyIsDifferentFromDisconnected() {
        val connected = hubSnapshot(emptyList())
        assertTrue(connected.connected)
        assertTrue(connected.items.isEmpty())
        assertNull(connected.media)
        assertFalse(HubState().connected)
    }

    @Test fun keepsMultipleItemsFromOneAppButNotTheirSummary() {
        val first = notice("a", 10, group = "messages")
        val second = notice("b", 20, group = "messages")
        val summary = notice("all", 30, group = "messages", summary = true)
        val other = notice("other", 15, group = "news", summary = true)
        val result = hubSnapshot(listOf(first, summary, second, other))
        assertEquals(listOf(second.item, other.item, first.item), result.items)
    }

    @Test fun newestVersionWinsAndTiedKeysAreStable() {
        val old = notice("b", 1)
        val replacement = notice("b", 2)
        val other = notice("a", 2)
        val result = hubSnapshot(listOf(old, replacement, other))
        assertEquals(listOf(other.item, replacement.item), result.items)
    }

    @Test fun suppressesPermanentNoiseAndItsSummaryButKeepsCalls() {
        val service = notice("service", 20, group = "system", permanent = true)
        val summary = notice("summary", 21, group = "system", summary = true)
        val call = notice("call", 10, permanent = true, person = true)
        val result = hubSnapshot(listOf(service, summary, call))
        assertEquals(listOf(call.item), result.items)
        assertFalse(result.items.single().canDismiss)
    }

    @Test fun exposesOnlyNewestMediaLineAndNeverCountsPlayersAsMessages() {
        val one = notice("one", 1, media = true)
        val two = notice("two", 2, permanent = true, media = true)
        val regular = notice("regular", 3)
        val result = hubSnapshot(listOf(one, regular, two))
        assertEquals(MediaLine(two.item.title, two.item.body), result.media)
        assertEquals(listOf(regular.item), result.items)
        assertNull(hubSnapshot(listOf(regular)).media)
    }

    private fun notice(
        key: String,
        time: Long,
        group: String = key,
        summary: Boolean = false,
        permanent: Boolean = false,
        person: Boolean = false,
        media: Boolean = false,
    ) = Notice(
        item = HubItem(
            key = key, packageName = "test.app", app = "Приложение", title = key, body = "Текст",
            time = time, canReply = false, canDismiss = !permanent, isPerson = person,
        ),
        groupKey = group, summary = summary, permanent = permanent, media = media,
    )
}
