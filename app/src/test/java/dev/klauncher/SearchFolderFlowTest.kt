package dev.klauncher

import android.app.Activity
import android.content.Intent
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import dev.klauncher.FileSearchTest.Row
import dev.klauncher.FileSearchTest.Storage
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class SearchFolderFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val activity get() = compose.activity
    private val ui get() = activity.launcher
    private val authority = "com.android.externalstorage.documents"
    private val parent = "primary:Documents/Учёба"
    private val tree = DocumentsContract.buildTreeDocumentUri(authority, parent)
    private val pdf = Row("$parent/Отчёт.pdf", "Отчёт.pdf", "application/pdf")
    private val storage = Storage()

    @Before fun setUp() {
        storage.attachInfo(activity.application, ProviderInfo().apply {
            authority = this@SearchFolderFlowTest.authority
            exported = true
        })
        ShadowContentResolver.registerProviderInternal(authority, storage)
        storage.docs[parent] = listOf(Row(parent, "Учёба", Document.MIME_TYPE_DIR))
        storage.docs[checkNotNull(pdf.id)] = listOf(pdf)
        storage.children[parent] = listOf(pdf, Row("$parent/readme.txt", "readme.txt"))
    }

    private fun waitFor(condition: () -> Boolean) {
        compose.waitUntil(5000) { compose.waitForIdle(); condition() }
    }

    private fun choose(cancel: Boolean = false) {
        compose.onNodeWithText("Выбрать папку").performScrollTo().performClick()
        compose.runOnIdle {
            val intent = shadowOf(activity).nextStartedActivity
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
            assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val request = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            val result = if (cancel) Activity.RESULT_CANCELED else Activity.RESULT_OK
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, result, Intent().setData(tree)))
        }
        if (!cancel) waitFor { ui.sources.folder == tree }
    }

    private fun search(text: String) {
        compose.runOnIdle {
            if (ui.page != Page.SEARCH) ui.search()
            ui.changeQuery(text)
        }
        waitFor { !ui.universal.loading && !ui.contacts.loading }
    }

    @Test fun pickerIsExplicitAndOpeningGrantsOnlyOneFileReadAccess() {
        search("file отчёт.pdf")
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(ui.universal.filesOnly)
        compose.runOnIdle { ui.enter() }
        assertEquals(Section.SOURCES, ui.prefs.section)
        choose(cancel = true)
        assertNull(ui.sources.folder)
        assertTrue(storage.queries.isEmpty())
        choose()
        assertEquals(tree, FileSearch(activity).folder)
        assertNull(shadowOf(activity).lastRequestedPermission)
        search("отчет")
        compose.onNodeWithText("Отчёт.pdf").assertIsDisplayed()
        search("файл отчёт.pdf")
        assertEquals(1, storage.scanned.size)
        assertEquals(1, ui.results.size)
        assertFalse(storage.scannedOnMain)
        assertNull(shadowOf(activity).nextStartedActivity)
        compose.onNodeWithText("Отчёт.pdf").performClick()
        waitFor { shadowOf(activity).peekNextStartedActivity() != null }
        val open = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, open.action)
        assertEquals(DocumentsContract.buildDocumentUriUsingTree(tree, pdf.id), open.data)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, open.flags)
        assertEquals("application/pdf", open.type)
        assertFalse(open.data.toString().contains("file "))
    }

    @Test fun revocationOnReturnDropsNamesDisconnectReleasesAccessAndNoClipOrCommandCanScan() {
        search("sources")
        compose.runOnIdle { ui.enter() }
        assertEquals(Section.SOURCES, ui.prefs.section)
        choose()
        for (text in listOf("gh отчёт", "n отчёт", "clip отчёт", "? отчёт", "1+2", "https://example.org")) {
            search(text)
            assertTrue(storage.scanned.isEmpty())
        }
        search("file отчет")
        assertEquals("Отчёт.pdf", ui.results.single().title)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertTrue(ui.universal.rows.isEmpty())
        activity.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor { !ui.universal.loading }
        assertTrue(ui.results.isEmpty())
        assertTrue(ui.universal.fileNotice.contains("Нет доступа"))
        compose.runOnIdle { ui.showPreferences(Section.SOURCES) }
        compose.onNodeWithText("Отключить папку").performScrollTo().performClick()
        assertNull(ui.sources.folder)
        choose()
        assertEquals(1, activity.contentResolver.persistedUriPermissions.size)
        compose.onNodeWithText("Отключить папку").performScrollTo().performClick()
        assertTrue(activity.contentResolver.persistedUriPermissions.isEmpty())
        assertNull(FileSearch(activity).folder)
    }

    @Test fun universalLateFilesCannotMoveAManualSelectionOrLaunchAfterLeaving() {
        compose.runOnIdle { ui.showPreferences(Section.SOURCES) }
        choose()
        val gate = java.util.concurrent.CountDownLatch(1)
        storage.beforeQuery = { if (it == parent) check(gate.await(8, java.util.concurrent.TimeUnit.SECONDS)) }
        try {
            compose.runOnIdle {
                ui.shelf.addNote("Отчёт один")
                ui.shelf.addNote("Отчёт два")
                ui.search()
                ui.changeQuery("отчет")
            }
            waitFor { ui.universal.rows.size == 2 }
            compose.runOnIdle { ui.move(1) }
            val selected = ui.results[ui.cursor].index.id
            gate.countDown()
            waitFor { !ui.universal.loading }
            assertEquals(3, ui.universal.rows.size)
            assertEquals(selected, ui.results[ui.cursor].index.id)
            compose.runOnIdle { ui.refreshDay() }
            assertEquals(selected, ui.results[ui.cursor].index.id)
            waitFor { !ui.universal.loading }
            assertEquals(selected, ui.results[ui.cursor].index.id)
            search("Отчёт.pdf")
            assertTrue(ui.universal.filesOnly)
            assertTrue(ui.results.single() is Entry.Local)
            compose.runOnIdle { ui.enter(); ui.home() }
            waitFor { !ui.universal.loading && ui.page == Page.HOME }
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            gate.countDown()
        }
    }

    @Test fun changedFileCannotLaunchAndAliasBeatsFilePrefix() {
        compose.runOnIdle { ui.showPreferences(Section.SOURCES) }
        choose()
        search("file отчет")
        storage.docs.clear()
        compose.runOnIdle { ui.enter() }
        waitFor { storage.scanned.size == 2 && !ui.universal.loading }
        assertNull(shadowOf(activity).nextStartedActivity)
        compose.runOnIdle {
            ui.commands.edit(QuickRule("file", "Мой поиск", QuickRule.SHARE))
            checkNotNull(ui.commands.save())
        }
        search("file отчет")
        assertTrue(ui.results.single() is Entry.Quick)
        assertFalse(ui.universal.filesOnly)
        assertNull(shadowOf(activity).nextStartedActivity)
    }
}
