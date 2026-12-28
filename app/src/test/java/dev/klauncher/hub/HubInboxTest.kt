package dev.klauncher.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HubInboxTest {
    private val latest = HubItem("latest", "org.chat", "Чат", "Ира", "Привет", 20, true, true, true,
        conversationId = "same-id", group = "messages")
    private val earlier = latest.copy(key = "earlier", title = "Другое имя", body = "Ждём поезд", time = 10)
    private val work = latest.copy(key = "work", profile = 10)
    private val otherApp = latest.copy(key = "other", packageName = "org.other")
    private val all = listOf(earlier, latest, work, otherApp)

    private fun groups(filter: HubFilter = HubFilter(), marks: HubMarks = HubMarks(), masked: Boolean = false) =
        hubGroups(all, filter, marks, masked, null)

    @Test fun scopedConversationsCollapseButAllIndividualChildrenStayAccessible() {
        val groups = groups()
        assertEquals(listOf(latest, work, otherApp), groups.map { it.first })
        assertEquals(listOf(latest, earlier), groups.first().members)
        val children = hubGroups(all, HubFilter(), HubMarks(), false, latest.thread)
        assertEquals(listOf(latest, earlier), children.map { it.first })
        assertTrue(children.all { it.members.size == 1 })
        assertNotEquals(latest.thread, latest.copy(conversationId = "someone-else").thread)
    }

    @Test fun explicitGroupsDoNotJoinUnrelatedMessagesOrUnstructuredNotices() {
        val message = latest.copy(conversationId = null)
        assertNotEquals(message.thread, message.copy(title = "Олег").thread)
        val news = message.copy(isPerson = false)
        assertEquals(news.thread, news.copy(title = "Новости дня").thread)
        val ungrouped = news.copy(group = null)
        val rows = hubGroups(listOf(ungrouped, ungrouped.copy(key = "two")), HubFilter(), HubMarks(), false, null)
        assertEquals(2, rows.size)
    }

    @Test fun summariesRequireAChildInTheSameProfileAndPackage() {
        val child = Notice(latest, "raw", false, false, false)
        val summary = child.copy(item = earlier, summary = true)
        val result = hubSnapshot(listOf(child, summary, summary.copy(item = work), summary.copy(item = otherApp)))
        assertEquals(setOf(latest, work, otherApp), result.items.toSet())
    }

    @Test fun filtersIncludeOlderMessageContentButMaskCannotProbeHiddenText() {
        val terms = HubFilter(query = "поезд ЖДЕМ")
        assertEquals(earlier, groups(terms).single().first)
        assertTrue(groups(terms, masked = true).isEmpty())
        assertEquals(work, groups(HubFilter(query = "чат", source = work.source), masked = true).single().first)
        assertTrue(groups(terms.copy(source = work.source)).isEmpty())
    }

    @Test fun favoritesAndImportantVersionsNeverApplyToOtherProfilesOrReusedKeys() {
        val marks = HubMarks(setOf(otherApp.source.id), setOf(requireNotNull(work.thread).favoriteId), setOf(earlier.versionId))
        assertEquals(listOf(work, otherApp), groups(HubFilter(scope = HubScope.FAVORITES), marks).map { it.first })
        assertEquals(earlier, groups(HubFilter(scope = HubScope.IMPORTANT), marks).single().first)
        assertTrue(groups(marks = marks).first().important)
        assertFalse(marks.important(earlier.copy(time = 100)))
        assertFalse(marks.important(earlier.copy(profile = 10)))
    }
}
