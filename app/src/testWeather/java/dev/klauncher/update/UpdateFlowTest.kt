package dev.klauncher.update

import android.app.Activity
import androidx.activity.compose.setContent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.klauncher.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-rRU-w360dp-h400dp-port-xxhdpi")
class UpdateFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private var now = 1_798_461_000_000L
    private var unmetered = false
    private val sample = Release("0.6.0", 101, 3, "a".repeat(64))
    private val fake = Fixture()
    private val services = UpdateServices(fake, fake)
    private fun state() = UpdateState(compose.activity, services, { now }, { unmetered })

    private fun settled(state: UpdateState, condition: () -> Boolean = { true }) {
        compose.waitUntil(5000) { compose.waitForIdle(); !state.busy && condition() }
    }

    private fun enable(state: UpdateState) {
        compose.runOnIdle { state.toggleAutomatic() }
        settled(state) { fake.checks > 0 }
    }

    @Test fun manualCheckDoesNotOptIntoAutomaticUpdatesOrRequireAnAccount() {
        val state = state()
        compose.runOnIdle { repeat(5) { state.tick() }; state.togglePreload(); state.download() }
        compose.waitForIdle()
        assertEquals(0, fake.checks)
        assertFalse(state.automatic || state.preload)
        fake.failure = UpdateIssue.ACCESS
        compose.runOnIdle { state.refresh() }
        settled(state)
        assertEquals(UpdateIssue.ACCESS.message, state.problem)
        assertEquals(0L, state.checkedAt)
        fake.failure = null
        compose.runOnIdle { state.refresh() }
        settled(state)
        assertEquals(2, fake.checks)
        assertEquals(now, state.checkedAt)
        assertFalse(state.automatic || state.preload)
        assertEquals(0, fake.downloads + fake.launches)
    }

    @Test fun automaticChecksAreDailyManualChecksBypassDelayAndDisableSurvivesRestart() {
        val state = state()
        enable(state)
        assertEquals(1, fake.checks)
        now += 86_399_999
        compose.runOnIdle { repeat(8) { state.tick() } }
        assertEquals(1, fake.checks)
        fake.latest = sample
        now++
        compose.runOnIdle { repeat(8) { state.tick() } }
        settled(state)
        assertEquals(2, fake.checks)
        assertEquals(sample, state.release)
        assertEquals(0, fake.downloads)
        compose.runOnIdle { state.refresh() }
        settled(state)
        assertEquals(3, fake.checks)
        compose.runOnIdle { state.toggleAutomatic() }
        val resumed = state()
        assertEquals(sample, resumed.release)
        assertFalse(resumed.automatic)
        now += 2 * 86_400_000L
        compose.runOnIdle { resumed.tick() }
        settled(resumed)
        assertEquals(3, fake.checks)
        fake.latest = null
        compose.runOnIdle { resumed.refresh() }
        settled(resumed)
        assertEquals(4, fake.checks)
        assertNull(resumed.release)
        assertNull(state().release)
    }

    @Test fun preloadRequiresUnmeteredNetworkAndNeverLaunchesAnInstaller() {
        val state = state()
        fake.latest = sample
        enable(state)
        compose.runOnIdle { state.togglePreload(); state.tick() }
        assertTrue(state.preload)
        assertEquals(0, fake.downloads)
        unmetered = true
        compose.runOnIdle { state.tick(); state.tick() }
        settled(state)
        assertTrue(state.downloaded)
        assertEquals(1, fake.downloads)
        assertEquals(1, fake.validations)
        assertEquals(0, fake.permissionRequests + fake.launches)
        val resumed = state()
        compose.runOnIdle { resumed.tick() }
        settled(resumed) { resumed.downloaded }
        compose.runOnIdle { resumed.install() }
        settled(resumed)
        assertEquals(1, fake.permissionRequests)
        fake.permission = true
        compose.runOnIdle { resumed.refreshPermission() }
        assertEquals(0, fake.launches)
        compose.runOnIdle { resumed.install() }
        settled(resumed)
        assertEquals(1, fake.launches)
        assertEquals(3, fake.validations)
        assertEquals(1, fake.downloads)
    }

    @Test fun failedDailyCheckDoesNotPreloadTheOldAssetOrLoop() {
        val state = state()
        fake.latest = sample
        enable(state)
        compose.runOnIdle { state.togglePreload() }
        unmetered = true
        now += 86_400_000L
        fake.failure = UpdateIssue.NETWORK
        compose.runOnIdle { state.tick() }
        settled(state)
        assertEquals(UpdateIssue.NETWORK.message, state.problem)
        assertEquals(2, fake.checks)
        fake.failure = null
        now += 60_000L
        compose.runOnIdle { repeat(3) { state.tick() } }
        settled(state)
        assertEquals(2, fake.checks)
        assertEquals(0, fake.downloads)
        compose.runOnIdle { state.refresh() }
        settled(state)
        assertEquals(3, fake.checks)
        assertEquals(1, fake.downloads)
    }

    @Test fun leavingWhileValidatingCancelsTheInstallerHandoff() {
        val state = state()
        fake.latest = sample
        fake.permission = true
        enable(state)
        compose.runOnIdle { state.download() }
        settled(state)
        compose.runOnIdle { state.install(); state.leave() }
        settled(state)
        assertEquals(0, fake.launches + fake.permissionRequests)
        assertTrue(state.downloaded)
        compose.runOnIdle { state.install() }
        settled(state)
        assertEquals(1, fake.launches)
    }

    @Test fun newBuildInvalidatesCatalogAndPrunesOnlyItsOwnStaleFiles() {
        val cache = UpdateCache(compose.activity)
        val state = state()
        fake.latest = sample
        enable(state)
        assertEquals(sample, cache.restore())
        cache.prefs.edit().putInt("base", BuildConfig.VERSION_CODE - 1).apply()
        val upgraded = state()
        assertNull(upgraded.release)
        assertEquals(0L, upgraded.checkedAt)
        assertTrue(upgraded.automatic)
        val apk = cache.file(sample)
        val dir = apk.parentFile!!
        dir.mkdirs()
        apk.writeText("apk")
        val old = File(dir, "partial-101.apk").apply { writeText("x"); setLastModified(1) }
        val active = File(dir, "partial-102.apk").apply { writeText("x") }
        val unrelated = File(dir, "user.apk").apply { writeText("x"); setLastModified(1) }
        cache.discardExcept(null)
        assertFalse(apk.exists() || old.exists())
        assertTrue(active.exists() && unrelated.exists())
    }

    @Test fun interruptedOrChangedFilesNeverReachTheInstaller() {
        val state = state()
        val cache = UpdateCache(compose.activity)
        fake.latest = sample
        fake.permission = true
        enable(state)
        fake.failure = UpdateIssue.NETWORK
        compose.runOnIdle { state.download() }
        settled(state)
        assertFalse(state.downloaded)
        assertEquals(UpdateIssue.NETWORK.message, state.problem)
        assertTrue(cache.file(sample).parentFile!!.listFiles()!!.isEmpty())
        fake.failure = null
        compose.runOnIdle { state.download() }
        settled(state)
        assertTrue(state.downloaded)
        cache.file(sample).writeText("bad")
        compose.runOnIdle { state.install() }
        settled(state)
        assertFalse(state.downloaded)
        assertEquals(UpdateIssue.INVALID.message, state.problem)
        assertFalse(cache.file(sample).exists())
        assertEquals(0, fake.launches)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun notesSurviveRestartAndCanBeReadBeforeDownloadAndInstall() {
        val activity = compose.activity
        val notes = (1..20).joinToString("\n") { "• Изменение $it в поиске приложений" }
        fake.latest = sample.copy(notes = notes)
        val previous = state()
        compose.runOnIdle { previous.refresh() }
        settled(previous)
        val state = state()
        assertEquals(fake.latest, state.release)
        val ui = compose.runOnIdle {
            Launcher(activity, updates = state).also {
                activity.setContent { LauncherScreen(it) }
                it.showPreferences(Section.UPDATES)
            }
        }
        compose.onNodeWithText("Что нового").assertIsDisplayed()
        compose.runOnIdle { ui.move(1); ui.enter() }
        val title = compose.onNodeWithText("Что нового в 0.6.0")
        title.assertIsDisplayed()
        compose.onNodeWithText(notes).assertIsDisplayed()
        fun offset() = compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        title.performKeyInput { pressKey(Key.J) }
        assertTrue(offset() > 0f)
        title.performKeyInput { pressKey(Key.DirectionUp) }
        assertEquals(0f, offset(), 1f)
        title.performKeyInput { pressKey(Key.Escape) }
        title.assertDoesNotExist()
        assertEquals(Section.UPDATES, ui.prefs.section)
        assertEquals(1, ui.prefs.cursor)
        assertEquals(0, fake.downloads)

        fake.permission = true
        compose.onNodeWithText("Скачать 0.6.0").performClick()
        settled(state) { state.downloaded }
        compose.onNodeWithText("Установить 0.6.0").assertIsDisplayed()
        compose.onNodeWithText("Что нового").performClick()
        title.assertIsDisplayed()
        compose.onNodeWithText("Закрыть").performClick()
        title.assertDoesNotExist()
        assertEquals(0, fake.launches + fake.permissionRequests)
    }

    @Test fun uiShowsAnOptInCheckThenTheIndicatorAndAllowsRemovingTheDownload() {
        val activity = compose.activity
        val state = state()
        val ui = compose.runOnIdle {
            Launcher(activity, updates = state).also {
                activity.setContent { LauncherScreen(it) }
                it.showPreferences(Section.UPDATES)
            }
        }
        compose.onNodeWithText("Проверить сейчас").assertIsDisplayed()
        assertEquals(0, fake.checks)
        compose.onNodeWithText("Автопроверка").performClick()
        settled(state) { state.automatic && state.checkedAt > 0L }
        compose.onNodeWithText("Установлена свежая версия").assertIsDisplayed()
        fake.latest = sample
        compose.onNodeWithText("Проверить сейчас").performClick()
        settled(state) { state.release == sample }
        compose.onNodeWithText("Доступна версия 0.6.0").assertIsDisplayed()
        compose.onNodeWithText("Что нового").assertDoesNotExist()
        compose.runOnIdle { ui.home() }
        compose.onNodeWithText("↑ 0.6.0").performClick()
        assertEquals(Section.UPDATES, ui.prefs.section)
        compose.onNodeWithText("Скачать 0.6.0").performClick()
        settled(state) { state.downloaded }
        compose.onNodeWithText("Разрешить установку").assertIsDisplayed()
        assertEquals(0, fake.launches + fake.permissionRequests)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(5)
        compose.onNodeWithText("Удалить APK").performClick()
        settled(state) { !state.downloaded }
        assertFalse(UpdateCache(activity).file(sample).exists())
        assertFalse(state.preload)
        assertEquals(sample, state.release)
        assertEquals(0, ui.prefs.cursor)
        compose.onNodeWithText("Скачать 0.6.0").assertIsDisplayed()
    }

    private class Fixture : ReleaseFeed, ApkGate {
        var checks = 0
        var downloads = 0
        var validations = 0
        var launches = 0
        var permissionRequests = 0
        var permission = false
        var latest: Release? = null
        var failure: UpdateIssue? = null
        override suspend fun latest(): Release? {
            checks++
            failure?.let { throw UpdateError(it) }
            return latest
        }
        override suspend fun download(release: Release, destination: File) {
            downloads++
            destination.writeText("apk")
            failure?.let { throw UpdateError(it) }
        }
        override fun validate(file: File, release: Release) {
            validations++
            if (!file.exists() || file.readText() != "apk") throw UpdateError(UpdateIssue.INVALID)
        }
        override fun canInstall() = permission
        override fun requestPermission(activity: Activity) { permissionRequests++ }
        override fun launch(activity: Activity, file: File) { launches++ }
    }
}
