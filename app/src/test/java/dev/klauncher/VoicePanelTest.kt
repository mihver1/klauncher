package dev.klauncher

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class VoicePanelTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val activity get() = compose.activity
    private val ui get() = activity.launcher
    private val uri = Uri.parse("content://test.voice/document/speech")
    private val permission = Manifest.permission.RECORD_AUDIO
    private val opened = CompletableDeferred<Unit>()
    private val closed = CompletableDeferred<Unit>()
    private lateinit var model: VoiceModel

    // The Android UI and lifecycle are real. Supply a tiny signed-off fixture and a silent fake mic;
    // no native model or permission prompt outside Robolectric is needed for these tests.
    private fun setup(permissions: Boolean = true, install: Boolean = true,
        decode: suspend (ShortArray) -> String = { "заметка купить хлеб" },
    ) = compose.runOnIdle {
        val app = shadowOf(activity.application)
        if (permissions) app.grantPermissions(permission) else app.denyPermissions(permission)
        model = VoiceModel(activity.noBackupFilesDir, 3,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        if (install) model.file.writeText("abc")
        val input = object : VoiceCapture.Input {
            override fun start() { opened.complete(Unit) }
            override fun read(samples: ShortArray, offset: Int, count: Int) = 0
            override fun close() { closed.complete(Unit) }
        }
        val panel = VoicePanel(activity, model, { VoiceCapture({ input }) { 0L } }) { _, audio -> decode(audio) }
        ReflectionHelpers.setField(ui, "voice", panel)
    }

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(5000) { compose.waitForIdle(); condition() }
    }

    private fun press() = compose.runOnIdle {
        val start = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(start, start, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
        shadowOf(Looper.getMainLooper()).idleFor(320, TimeUnit.MILLISECONDS)
        start
    }

    private fun release(start: Long, flags: Int = 0) = compose.runOnIdle {
        activity.dispatchKeyEvent(KeyEvent(start, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
            KeyEvent.KEYCODE_ENTER, 0, 0, -1, 0, flags))
    }

    private fun pick(file: Uri?) {
        compose.onNodeWithText("Выбрать файл").performClick()
        compose.runOnIdle {
            val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
            // Robolectric records the same picker separately in both activity queues.
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, shadowOf(activity).nextStartedActivity.action)
            val result = if (file == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, result, Intent().setData(file)))
        }
        waitFor { ui.voice.step == VoiceStep.READY }
    }

    @Test fun pickerAcceptsOnlyVerifiedDocumentsAndRemovalDefaultsToKeep() {
        setup(permissions = false, install = false)
        compose.runOnIdle { ui.showVoice() }
        pick(null)
        pick(Uri.parse("file:///bad.onnx"))
        assertFalse(model.installed)
        val resolver = shadowOf(activity.contentResolver)
        resolver.registerInputStream(uri, "bad".byteInputStream())
        pick(uri)
        assertTrue(ui.voice.feedback.contains("SHA-256"))
        assertFalse(model.installed)
        resolver.registerInputStream(uri, "abc".byteInputStream())
        pick(uri)
        assertTrue(model.installed)
        assertTrue(ui.voice.installed)
        assertNull(shadowOf(activity).nextStartedActivity)
        compose.onNodeWithText("Удалить модель").performClick()
        compose.runOnIdle { ui.enter() }
        assertTrue(model.installed)
        compose.onNodeWithText("Удалить модель").performClick()
        compose.onNodeWithText("Удалить").performClick()
        assertFalse(model.installed)
        assertFalse(opened.isCompleted)
    }

    @Suppress("DEPRECATION")
    @Test fun microphoneGrantDoesNotStartRecordingAndDeniedHoldsAreInert() {
        setup(permissions = false)
        val start = press()
        release(start)
        assertEquals(Page.VOICE, ui.page)
        assertNull(shadowOf(activity).nextStartedActivity)
        compose.onNodeWithText("Разрешить микрофон").performClick()
        compose.runOnIdle {
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
            assertArrayEquals(arrayOf(permission), request.requestedPermissions)
            shadowOf(activity.application).grantPermissions(permission)
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED))
        }
        assertTrue(ui.voice.allowed)
        assertEquals(VoiceStep.READY, ui.voice.step)
        assertFalse(opened.isCompleted)
    }

    @Suppress("DEPRECATION")
    @Test fun deniedAccessAndLatePermissionResultsNeverOpenTheMic() {
        setup(permissions = false)
        compose.runOnIdle {
            ui.showVoice()
            ui.enter()
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED))
            assertFalse(ui.voice.allowed)
            assertEquals(VoiceStep.READY, ui.voice.step)
            assertTrue(ui.voice.feedback.contains("Нет доступа"))
            ui.home()
            ui.voice.permissionResult(true)
            assertEquals(Page.HOME, ui.page)
            assertFalse(opened.isCompleted)
        }
    }

    @Test fun openingByCustomCommandNeverStartsAudioAndCancelRestoresSearch() {
        setup()
        compose.runOnIdle {
            ui.search()
            ui.changeQuery("черновик")
            val rule = QuickRule("v", "Ввод", "command:VOICE")
            ui.runCommand(Invocation(rule))
            assertEquals(Page.VOICE, ui.page)
            assertEquals(VoiceStep.READY, ui.voice.step)
            assertFalse(opened.isCompleted)
            ui.back()
            assertEquals(Page.SEARCH, ui.page)
            assertEquals("черновик", ui.query)
        }
    }

    @Test fun silenceAndUnavailableEngineDoNotArmAnAction() {
        for (failure in listOf(false, true)) {
            setup { if (failure) throw UnsatisfiedLinkError() else "" }
            compose.runOnIdle { ui.showVoice(); ui.enter(); ui.enter() }
            waitFor { ui.voice.step == VoiceStep.READY }
            assertEquals(Page.VOICE, ui.page)
            assertTrue(ui.voice.feedback.contains(if (failure) "недоступен" else "Не расслышал"))
            assertEquals("", ui.query)
            compose.runOnIdle { ui.home() }
        }
    }

    @Test fun holdingEnterRecordsOnlyUntilKeyUpAndNeverSavesThePreview() {
        setup()
        val start = press()
        assertEquals(VoiceStep.RECORD, ui.voice.step)
        assertTrue(ui.voice.held)
        waitFor { opened.isCompleted }
        release(start)
        waitFor { closed.isCompleted && ui.page == Page.SEARCH }
        assertEquals("n купить хлеб", ui.query)
        assertTrue(ui.shelf.matches(ToolKind.NOTE, "").isEmpty())
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun losingFocusOrCancelledKeyUpDiscardsPartialAudio() {
        setup()
        val start = press()
        waitFor { opened.isCompleted }
        release(start, KeyEvent.FLAG_CANCELED)
        waitFor { closed.isCompleted }
        assertEquals(VoiceStep.READY, ui.voice.step)
        assertEquals(Page.VOICE, ui.page)
        compose.runOnIdle { ui.enter() }
        assertEquals(VoiceStep.RECORD, ui.voice.step)
        compose.runOnIdle { activity.onWindowFocusChanged(false) }
        assertEquals(VoiceStep.READY, ui.voice.step)
        assertEquals("", ui.query)
    }

    @Test fun pauseDuringAudioReleasesMicWithoutPublishingText() {
        setup()
        compose.runOnIdle { ui.showVoice() }
        compose.onNodeWithText("Записать фразу").performClick()
        waitFor { opened.isCompleted }
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        waitFor { closed.isCompleted }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(VoiceStep.READY, ui.voice.step)
        assertEquals(Page.VOICE, ui.page)
        assertEquals("", ui.query)
    }

    @Test fun homeWhileDecodingCancelsTheOperationAndDropsLateResults() {
        val cancelled = CompletableDeferred<Unit>()
        setup { try { awaitCancellation() } finally { cancelled.complete(Unit) } }
        compose.runOnIdle { ui.showVoice(); ui.enter() }
        waitFor { opened.isCompleted }
        compose.onNodeWithText("Готово").performClick()
        waitFor { ui.voice.step == VoiceStep.DECODE }
        compose.runOnIdle { ui.home() }
        waitFor { cancelled.isCompleted }
        assertEquals(Page.HOME, ui.page)
        assertEquals("", ui.query)
    }
}
