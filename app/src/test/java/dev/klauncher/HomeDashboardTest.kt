package dev.klauncher

import android.Manifest
import android.os.SystemClock
import android.view.KeyEvent
import android.view.KeyEvent.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.klauncher.hub.HubState
import dev.klauncher.hub.MediaLine
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class HomeDashboardTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun key(code: Int) = compose.runOnIdle {
        val t = SystemClock.uptimeMillis()
        compose.activity.dispatchKeyEvent(KeyEvent(t, t, ACTION_DOWN, code, 0))
        compose.activity.dispatchKeyEvent(KeyEvent(t, t + 40, ACTION_UP, code, 0))
    }

    private fun awaitRow(title: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).assertIsDisplayed()
    }

    @Test fun liveSignalsShowOnlyTheNearestReminderAndOpenTheirOwnLists() {
        val ui = compose.activity.launcher
        val store = ToolAlarms(compose.activity)
        val first = compose.runOnIdle {
            shadowOf(compose.activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val now = System.currentTimeMillis()
            checkNotNull(store.schedule("Чай", now + 60_000, timer = true))
            checkNotNull(store.schedule("Написать", now + 180_000, timer = false))
            checkNotNull(store.schedule("Позвонить", now + 120_000, timer = false))
        }
        awaitRow("Чай")
        awaitRow("Позвонить")
        compose.onNodeWithText("Написать").assertDoesNotExist()
        compose.runOnIdle { assertTrue(store.cancel(first.id)) }
        awaitRow("Написать")
        compose.onNodeWithText("Позвонить").assertDoesNotExist()
        compose.onNodeWithText("Написать").performClick()
        assertEquals(Page.ALARMS, ui.page)
        assertEquals(ToolKind.REMINDER, ui.alarms.kind)
        key(KEYCODE_ESCAPE)
        awaitRow("Чай")
        compose.onNodeWithText("Чай").performClick()
        assertEquals(ToolKind.TIMER, ui.alarms.kind)
        compose.runOnIdle { ui.showLayout() }
        val before = ui.layout.blocks.indexOf(HomeBlock.TOOLS)
        compose.onNodeWithContentDescription("Выше · ${HomeBlock.TOOLS.title}").performClick()
        assertEquals(before - 1, ui.layout.blocks.indexOf(HomeBlock.TOOLS))
        assertTrue(ui.layout.enabled(HomeBlock.TOOLS))
        compose.onNodeWithText(HomeBlock.TOOLS.title).performClick()
        key(KEYCODE_ESCAPE)
        compose.onNodeWithText("Чай").assertDoesNotExist()
        compose.onNodeWithText("Написать").assertDoesNotExist()
        assertEquals(2, store.active().size)
    }

    @Test fun onlyTheExplicitlyChosenNoteExposesItsFirstLineAndTapOpensIt() {
        val ui = compose.activity.launcher
        compose.runOnIdle {
            ui.shelf.addNote("Список дел\nСкрытая строка")
            ui.openTool(ToolKind.NOTE)
            ui.shelf.act(ShelfAction.PIN)
            ui.home()
        }
        compose.onNodeWithText("Список дел", substring = true).assertDoesNotExist()
        compose.runOnIdle { ui.showLayout() }
        key(KEYCODE_P)
        compose.onNodeWithText("Показать").performClick()
        key(KEYCODE_ESCAPE)
        compose.onNodeWithText("Скрытая строка", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Список дел").performClick()
        assertEquals(Page.SHELF, ui.page)
        assertTrue(ui.shelf.reading)
        assertEquals(ui.layout.noteId, ui.shelf.selected?.id)
        compose.runOnIdle { ui.showLayout() }
        key(KEYCODE_R)
        key(KEYCODE_ESCAPE)
        compose.onNodeWithText("Список дел", substring = true).assertDoesNotExist()
    }

    @Test fun taskStripFollowsManualOrderFocusPrivacyAndLayout() {
        val ui = compose.activity.launcher
        val tasks = ui.tasks.store
        val first = dev.klauncher.tasks.LocalTask("Забрать документы")
        val second = dev.klauncher.tasks.LocalTask("Купить молоко")
        val third = dev.klauncher.tasks.LocalTask("Список покупок")
        compose.onNodeWithText("ЗАДАЧИ").assertDoesNotExist()
        compose.runOnIdle {
            val layout = ui.layout
            while (layout.blocks.first() != HomeBlock.TASKS) layout.reorder(layout.blocks.indexOf(HomeBlock.TASKS), -1)
            for (task in listOf(first, second, third)) {
                assertNull(tasks.save(task))
                assertNull(tasks.plan(task.id, ui.now.toLocalDate()))
            }
            assertNull(tasks.reorder(third.id, -2))
        }
        awaitRow("Сегодня · 3")
        compose.onNodeWithText(second.title).assertDoesNotExist()
        compose.onNodeWithText(first.title).performClick()
        assertEquals(TaskTab.TODAY, ui.tasks.tab)
        assertEquals(first.id, ui.tasks.current?.id)
        compose.runOnIdle {
            ui.home()
            assertNull(tasks.startFocus(second.id, ui.now.toLocalDate(), ui.now.toInstant().minusSeconds(420)))
            assertNull(tasks.pauseFocus(ui.now.toInstant()))
        }
        awaitRow("Фокус · пауза · 7 мин")
        compose.onNodeWithText(first.title).assertDoesNotExist()
        compose.onNodeWithText(third.title).assertIsDisplayed()
        compose.onNodeWithText(second.title).performClick()
        assertEquals(TaskTab.FOCUS, ui.tasks.tab)
        compose.runOnIdle { ui.home(); ui.hubTools.togglePrivacy() }
        awaitRow("Сегодня · 3")
        compose.onNodeWithText(second.title).assertDoesNotExist()
        compose.onNodeWithText(third.title).assertDoesNotExist()
        compose.onNodeWithText("Сегодня · 3").performClick()
        assertEquals(TaskTab.TODAY, ui.tasks.tab)
        assertEquals(TaskPane.LIST, ui.tasks.pane)
        compose.runOnIdle { ui.home(); ui.layout.choose(0) }
        compose.onNodeWithText("ЗАДАЧИ").assertDoesNotExist()
        assertEquals(second.id, tasks.focus?.taskId)
    }

    @Test fun privateHubNeverDisplaysMediaOnHome() {
        val ui = compose.activity.launcher
        compose.runOnIdle { ui.updateHub(HubState(connected = true, media = MediaLine("Эфир", "Ведущий"))) }
        compose.onNodeWithText("Эфир").assertIsDisplayed()
        compose.runOnIdle { ui.showHub() }
        key(KEYCODE_P)
        key(KEYCODE_SPACE)
        assertEquals(Page.HOME, ui.page)
        assertTrue(ui.hubTools.privateMode)
        compose.onNodeWithText("Эфир").assertDoesNotExist()
        compose.onNodeWithText("Ведущий").assertDoesNotExist()
        if (!BuildConfig.WEATHER_ENABLED) compose.onNodeWithText("Сеть · нет данных").assertIsDisplayed()
    }
}
