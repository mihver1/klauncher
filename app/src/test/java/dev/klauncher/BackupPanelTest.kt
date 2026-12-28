package dev.klauncher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.ByteArrayOutputStream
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
class BackupPanelTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val uri = Uri.parse("content://test.backup/document/settings")

    private fun key(code: Int) = compose.runOnIdle {
        val t = SystemClock.uptimeMillis()
        compose.activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        compose.activity.dispatchKeyEvent(KeyEvent(t, t + 40, KeyEvent.ACTION_UP, code, 0))
    }

    private fun result(action: String, data: Uri?) = compose.runOnIdle {
        val activity = compose.activity
        val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
        assertEquals(action, request.intent.action)
        if (action == Intent.ACTION_CREATE_DOCUMENT) {
            assertEquals("application/json", request.intent.type)
            assertEquals("klauncher.json", request.intent.getStringExtra(Intent.EXTRA_TITLE))
        }
        val status = if (data == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, status, Intent().setData(data)))
    }

    private fun awaitTransfer(panel: BackupPanel) {
        compose.waitUntil(5000) { compose.waitForIdle(); !panel.busy }
    }

    @Test fun keyboardExportAndTouchImportUseOnlySystemDocumentsAndAllowCancellation() {
        val activity = compose.activity
        val panel = activity.backup
        compose.runOnIdle { activity.launcher.showBackup() }
        compose.onNodeWithText("JSON не зашифрован", substring = true).assertIsDisplayed()
        key(KeyEvent.KEYCODE_E)
        result(Intent.ACTION_CREATE_DOCUMENT, null)
        assertEquals("Экспорт отменён", panel.feedback)
        compose.onNodeWithText("Импорт").performClick()
        result(Intent.ACTION_OPEN_DOCUMENT, null)
        assertTrue(panel.feedback.startsWith("Импорт отменён"))
        key(KeyEvent.KEYCODE_I)
        result(Intent.ACTION_OPEN_DOCUMENT, Uri.parse("file:///invalid"))
        assertNull(panel.preview)
        assertTrue(panel.feedback.contains("Файлы"))
        key(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(Page.HOME, activity.launcher.page)
    }

    @Test fun exportWritesCurrentSettingsOffMainAndMalformedImportCannotChangeThem() {
        val activity = compose.activity
        val panel = activity.backup
        val resolver = shadowOf(activity.contentResolver)
        val output = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                check(Thread.currentThread() !== Looper.getMainLooper().thread)
                super.write(bytes, offset, length)
            }
        }
        resolver.registerOutputStream(uri, output)
        compose.runOnIdle {
            activity.launcher.prefs.chooseTint(Tint.ROSE)
            activity.launcher.showBackup()
        }
        val before = panel.current
        compose.onNodeWithText("Экспорт").performClick()
        result(Intent.ACTION_CREATE_DOCUMENT, uri)
        awaitTransfer(panel)
        assertEquals("Копия сохранена", panel.feedback)
        assertEquals(before, LauncherBackup.read(output.toByteArray().inputStream()))
        resolver.registerInputStream(uri, "{}".byteInputStream())
        key(KeyEvent.KEYCODE_I)
        result(Intent.ACTION_OPEN_DOCUMENT, uri)
        awaitTransfer(panel)
        assertTrue(panel.feedback, panel.feedback.contains("Некорректная"))
        assertNull(panel.preview)
        assertEquals(before, panel.current)
    }

    @Test fun previewDefaultsToCancelAndConfirmationUsesOnlyTheReviewedSnapshot() {
        val activity = compose.activity
        val panel = activity.backup
        val resolver = shadowOf(activity.contentResolver)
        val incoming = LauncherBackup(mapOf('M' to "maps/maps.Main"), emptyList(), Tint.MINT)
        compose.runOnIdle { activity.launcher.showBackup() }
        val before = panel.current
        fun review() {
            resolver.registerInputStream(uri, incoming.encode().inputStream())
            key(KeyEvent.KEYCODE_I)
            result(Intent.ACTION_OPEN_DOCUMENT, uri)
            awaitTransfer(panel)
            assertEquals(panel.feedback, incoming, panel.preview)
            assertEquals(0, panel.cursor)
            assertEquals(before, panel.current)
            // Robolectric records the picker separately in both activity queues. Nothing else should launch.
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, shadowOf(activity).nextStartedActivity?.action)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
        review()
        key(KeyEvent.KEYCODE_ENTER)
        assertNull(panel.preview)
        assertEquals(before, panel.current)
        review()
        resolver.registerInputStream(uri, before.encode().inputStream())
        key(KeyEvent.KEYCODE_K)
        compose.onNodeWithText("Заменить настройки").performClick()
        awaitTransfer(panel)
        compose.waitForIdle()
        assertEquals(incoming, compose.activity.backup.current)
        assertEquals(Page.HOME, compose.activity.launcher.page)
    }
}
