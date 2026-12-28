package dev.klauncher

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.KeyEvent.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowClipboardManager

@Implements(ClipboardManager::class)
class CountingClipboard : ShadowClipboardManager() {
    var reads = 0
    var denied = false

    @Implementation override fun getPrimaryClip(): ClipData? {
        reads++
        if (denied) throw SecurityException()
        return super.getPrimaryClip()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi", shadows = [CountingClipboard::class])
class TextShelfTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val clipboard get() = checkNotNull(compose.activity.getSystemService(ClipboardManager::class.java))

    private fun key(code: Int, shift: Boolean = false) = compose.runOnIdle {
        val t = SystemClock.uptimeMillis()
        val modifiers = if (shift) META_SHIFT_ON else 0
        compose.activity.dispatchKeyEvent(KeyEvent(t, t, ACTION_DOWN, code, 0, modifiers))
        compose.activity.dispatchKeyEvent(KeyEvent(t, t + 40, ACTION_UP, code, 0, modifiers))
    }

    @Test fun quickCreatePinAndConfirmedDeleteFollowTheSameRecord() {
        val ui = compose.activity.launcher
        val shelf = ui.shelf
        compose.runOnIdle { ui.search(); ui.changeQuery("n Первая") }
        assertTrue(shelf.matches(ToolKind.NOTE, "").isEmpty())
        key(KEYCODE_ENTER)
        assertEquals(Page.HOME, ui.page)
        val first = shelf.matches(ToolKind.NOTE, "").single()
        compose.runOnIdle { shelf.addNote("Вторая"); ui.openTool(ToolKind.NOTE) }
        key(KEYCODE_K)
        assertEquals(first, shelf.selected)
        key(KEYCODE_ALT_LEFT)
        compose.onNodeWithText("Закрепить").performClick()
        assertEquals(first.id, shelf.selected?.id)
        assertEquals(0, shelf.index)
        assertTrue(shelf.rows.first().pinned)
        key(KEYCODE_ENTER)
        key(KEYCODE_DEL)
        key(KEYCODE_DEL)
        assertEquals(2, shelf.rows.size)
        key(KEYCODE_ESCAPE)
        assertTrue(shelf.reading)
        key(KEYCODE_D)
        compose.onNodeWithText("Удалить").performClick()
        assertEquals("Вторая", shelf.rows.single().text)
        assertEquals(shelf.rows.single(), shelf.selected)
        key(KEYCODE_ESCAPE)
        assertEquals(Page.HOME, ui.page)
    }

    @Test fun multilineDraftNeedsAnExplicitSaveAndCanLeaveTheCurrentFilter() {
        val ui = compose.activity.launcher
        val shelf = ui.shelf
        compose.runOnIdle { ui.openTool(ToolKind.NOTE) }
        compose.onNodeWithText("Новая").performClick()
        val text = "Заголовок\nВторая строка"
        compose.onNodeWithContentDescription("Текст заметки").performTextReplacement(text)
        assertTrue(shelf.rows.isEmpty())
        key(KEYCODE_ENTER, shift = true)
        val item = shelf.rows.single()
        assertEquals(text, item.text)
        key(KEYCODE_F)
        compose.onNodeWithContentDescription("Поиск").performTextReplacement("строка")
        compose.onNodeWithText("Готово").performClick()
        assertEquals("строка", shelf.filter)
        key(KEYCODE_ENTER)
        compose.onNodeWithText(text).assertIsDisplayed()
        key(KEYCODE_E)
        compose.runOnIdle { shelf.change("д".repeat(SAVED_TEXT_LIMIT + 1)) }
        key(KEYCODE_ENTER, shift = true)
        assertTrue(shelf.editing && shelf.problem.isNotEmpty())
        assertEquals(item, shelf.selected)
        compose.onNodeWithContentDescription("Текст заметки").performTextReplacement("Обновлено")
        key(KEYCODE_ESCAPE)
        compose.onNodeWithText("Продолжить").performClick()
        compose.onNodeWithText("Сохранить").performClick()
        assertEquals("", shelf.filter)
        assertEquals(item.id, shelf.selected?.id)
        assertEquals("Обновлено", shelf.selected?.text)
    }

    @Test fun onlyTheExplicitSaveActionReadsTheClipboardAndCopyReturnsHome() {
        val ui = compose.activity.launcher
        val manager = clipboard
        val tracker = shadowOf(manager) as CountingClipboard
        val before = tracker.reads
        val text = "  Две строки\nдля вставки  "
        manager.setPrimaryClip(ClipData.newPlainText("test", text))
        compose.runOnIdle { ui.search(); ui.changeQuery("clip строки"); ui.enter() }
        compose.onNodeWithText("Ничего не найдено").assertIsDisplayed()
        assertEquals(before, tracker.reads)
        compose.onNodeWithText("Сохранить из буфера").performClick()
        assertEquals(before + 1, tracker.reads)
        key(KEYCODE_V)
        assertEquals(before + 2, tracker.reads)
        assertEquals(text, ui.shelf.rows.single().text)
        assertTrue(ui.shelf.matches(ToolKind.NOTE, "").isEmpty())
        manager.setPrimaryClip(ClipData.newPlainText("test", "не сохранять"))
        key(KEYCODE_ENTER)
        compose.onNodeWithText(text).assertIsDisplayed()
        assertEquals(before + 2, tracker.reads)
        compose.onNodeWithText("Копировать").performClick()
        assertEquals(Page.HOME, ui.page)
        assertEquals(text, manager.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test fun deniedSensitiveNonTextMixedAndOversizedClipsAreNeverPersisted() {
        val ui = compose.activity.launcher
        val manager = clipboard
        val tracker = shadowOf(manager) as CountingClipboard
        fun plain(text: String) = ClipData.newPlainText("test", text)
        val secret = plain("secret").apply {
            description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        val uri = Uri.parse("content://example.invalid/secret")
        val mixed = ClipData("mixed", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN), ClipData.Item("label", null, uri))
        compose.runOnIdle {
            ui.openTool(ToolKind.CLIP)
            manager.setPrimaryClip(plain("denied"))
            tracker.denied = true
            ui.shelf.key('V')
            tracker.denied = false
            for (clip in listOf(secret, ClipData.newRawUri("uri", uri), ClipData.newIntent("intent", Intent()), mixed,
                plain("one").apply { addItem(ClipData.Item("two")) }, plain(" "), plain("x".repeat(SAVED_TEXT_LIMIT + 1)))) {
                manager.setPrimaryClip(clip)
                ui.shelf.key('V')
            }
            assertTrue(ui.shelf.rows.isEmpty())
            assertTrue(TextStore(compose.activity, ToolKind.CLIP).matches("").isEmpty())
        }
    }
}
