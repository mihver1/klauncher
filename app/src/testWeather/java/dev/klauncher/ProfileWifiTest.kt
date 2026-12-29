package dev.klauncher

import android.Manifest
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWifiInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileWifiTest {
    private val app = RuntimeEnvironment.getApplication()
    private val wifi = shadowOf(checkNotNull(app.getSystemService(WifiManager::class.java)))

    @Before fun grant() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun connection(name: String?, state: SupplicantState = SupplicantState.COMPLETED) {
        val info = ShadowWifiInfo.newInstance()
        shadowOf(info).setSupplicantState(state)
        if (name != null) shadowOf(info).setSSID(name)
        wifi.setConnectionInfo(info)
    }

    @Test fun connectedNameLosesOnlyAndroidQuotes() {
        val name = "  Home  \"5G\"  "
        connection(name)
        assertEquals(name, ProfileWifi.current(app))
    }

    @Test fun redactedBlankAndStaleNamesNeverMatch() {
        // Robolectric treats 0x as a hex constructor removed from the platform in API 35.
        assertNull(ProfileWifi.connectedName("0x"))
        for (name in listOf(null, "", "   ", "<unknown SSID>")) {
            connection(name)
            assertNull(name, ProfileWifi.current(app))
        }
        connection("Old", SupplicantState.DISCONNECTED)
        assertNull(ProfileWifi.current(app))
    }

    @Test fun automaticSelectionRequiresExplicitChoiceAndStopsUsingSsidWhenPausedOrRevoked() {
        connection("Office")
        val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val ui = controller.get().launcher
            val profiles = ui.profiles
            ui.showProfiles()
            val menu = profiles.menu
            menu.configure(LauncherProfile.WORK)
            menu.options().single { it.label == "Wi-Fi" }.activate()
            assertEquals("Office", profiles.wifi)
            assertFalse(profiles.store.configured)
            val stale = menu.options().single { it.label == "Office" }
            connection("Wrong network")
            stale.activate()
            assertFalse(profiles.store.configured)
            connection("Office")
            profiles.tick()
            menu.options().single { it.label == "Office" }.activate()
            assertTrue(profiles.store.configured)
            assertFalse(profiles.automatic)
            assertNull(profiles.wifi)
            profiles.enable()
            assertEquals(LauncherProfile.WORK, profiles.active)
            controller.pause()
            assertNull(profiles.wifi)
            connection("Other")
            controller.resume()
            assertEquals(LauncherProfile.HOME, profiles.active)
            connection("Office")
            profiles.tick()
            assertEquals(LauncherProfile.WORK, profiles.active)
            shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            profiles.tick()
            assertNull(profiles.wifi)
            assertEquals(LauncherProfile.HOME, profiles.active)
            assertNull(shadowOf(controller.get()).lastRequestedPermission)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun approximateOnlyOrRevokedAccessCannotReturnThePreviousName() {
        connection("Office")
        assertTrue(ProfileWifi.allowed(app))
        assertEquals("Office", ProfileWifi.current(app))
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertFalse(ProfileWifi.allowed(app))
        assertNull(ProfileWifi.current(app))

        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        wifi.setAccessWifiStatePermission(false)
        assertNull(ProfileWifi.current(app))
    }
}
