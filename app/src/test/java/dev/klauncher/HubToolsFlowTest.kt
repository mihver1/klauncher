package dev.klauncher

import android.view.KeyEvent
import android.view.KeyEvent.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import dev.klauncher.hub.HubHistory
import dev.klauncher.hub.HubItem
import dev.klauncher.hub.HubRetention
import dev.klauncher.hub.HubState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class HubToolsFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val ui get() = compose.activity.launcher
    private val latest = HubItem("a", "org.chat", "Чат", "Ира", "Привет", 20, true, true, true)
    private val older = latest.copy(key = "b", body = "Секрет", time = 10)

    private fun key(code: Int) = compose.runOnIdle {
        compose.activity.dispatchKeyEvent(KeyEvent(ACTION_DOWN, code))
        compose.activity.dispatchKeyEvent(KeyEvent(ACTION_UP, code))
    }

    @Test fun groupNavigationMaskedEditorAndTemplatesUseTheSelectedLiveVersionOnly() {
        compose.runOnIdle { ui.updateHub(HubState(true, listOf(latest, older))); ui.showHub() }
        assertEquals(listOf(latest), ui.notices)
        key(KEYCODE_ENTER)
        key(KEYCODE_J)
        assertEquals(older, ui.currentNotice)
        key(KEYCODE_ESCAPE)
        key(KEYCODE_Q)
        compose.onNode(hasSetTextAction()).performTextInput("секрет")
        key(KEYCODE_ENTER)
        assertEquals(listOf(older), ui.notices)
        key(KEYCODE_T)
        key(KEYCODE_ENTER)
        assertEquals(older, ui.replyTarget)
        assertEquals("Да, спасибо!", ui.replyDraft)
        compose.onNode(hasSetTextAction()).performTextInput("!")
        assertEquals("Да, спасибо!!", ui.replyDraft)
        key(KEYCODE_ESCAPE)
        key(KEYCODE_P)
        compose.onNodeWithText("Текст скрыт").assertIsDisplayed()
        compose.onNodeWithText("Ира").assertDoesNotExist()
        compose.onNodeWithText("Привет").assertDoesNotExist()
        key(KEYCODE_R)
        key(KEYCODE_T)
        assertNull(ui.replyTarget)
        assertEquals(HubPane.LIVE, ui.hubTools.pane)
        key(KEYCODE_P)
        key(KEYCODE_T)
        compose.runOnIdle { ui.updateHub(HubState(true, listOf(latest.copy(time = 50)))) }
        key(KEYCODE_ENTER)
        assertNull(ui.replyTarget)
        assertEquals("", ui.replyDraft)
    }

    @Test fun archiveIsReadOnlyEvenWhenALiveItemHasTheSameContent() {
        compose.runOnIdle { ui.updateHub(HubState(true, listOf(latest))); ui.showHub() }
        key(KEYCODE_H)
        assertEquals(HubRetention.OFF, ui.hubTools.retention)
        key(KEYCODE_ENTER)
        key(KEYCODE_J)
        key(KEYCODE_ENTER)
        assertEquals(HubRetention.DAY, ui.hubTools.retention)
        compose.runOnIdle {
            val store = HubHistory(compose.activity)
            val now = System.currentTimeMillis()
            store.clear(now - 2_000L)
            store.record(listOf(latest.copy(time = now - 1_000L)), now)
            ui.hubTools.refreshHistory()
        }
        assertEquals(1, ui.hubTools.records.size)
        assertNull(ui.currentNotice)
        key(KEYCODE_ENTER)
        assertEquals(HubPane.DETAIL, ui.hubTools.pane)
        listOf(KEYCODE_R, KEYCODE_D, KEYCODE_S, KEYCODE_T).forEach { key(it) }
        assertNull(ui.replyTarget)
        assertNull(ui.currentNotice)
        assertEquals(HubPane.DETAIL, ui.hubTools.pane)
        key(KEYCODE_ESCAPE)
        key(KEYCODE_X)
        key(KEYCODE_ENTER)
        assertTrue(ui.hubTools.records.isEmpty())
        key(KEYCODE_ESCAPE)
        assertEquals(latest, ui.currentNotice)
    }
}
