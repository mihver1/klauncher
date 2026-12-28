package dev.klauncher

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.os.Process
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowRoleManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeRequestTest {
    private val app = RuntimeEnvironment.getApplication()
    private val icon = Intent.makeMainActivity(ComponentName(app, MainActivity::class.java))
    private val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    @Test fun firstExplicitLaunchRequestsSystemHomeOnlyOnceEvenWhenDeclined() {
        val roles = app.getSystemService(RoleManager::class.java)!!
        ShadowRoleManager.addRoleHolder(RoleManager.ROLE_HOME, "other.launcher", Process.myUserHandle())
        val controller = Robolectric.buildActivity(MainActivity::class.java, icon).setup()
        try {
            val activity = controller.get()
            val expected = roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
            val request = shadowOf(activity).nextStartedActivity
            assertEquals(expected.action, request.action)
            // The framework owns the extra name; do not depend on a hidden API constant.
            val roleKey = expected.extras!!.keySet().single { expected.getStringExtra(it) == RoleManager.ROLE_HOME }
            assertEquals(RoleManager.ROLE_HOME, request.getStringExtra(roleKey))
            // Simulate coming back with no role and launching again from the icon.
            controller.pause().resume()
            assertNull(shadowOf(activity).nextStartedActivity)
            assertNull(activity.firstHomeRequest(icon))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun ordinaryHomeAndAlreadySelectedLauncherNeverPrompt() {
        assertNull(app.firstHomeRequest(home))
        ShadowRoleManager.addRoleHolder(RoleManager.ROLE_HOME, app.packageName, Process.myUserHandle())
        assertNull(app.firstHomeRequest(icon))
    }

    @Test fun unavailableRoleFallsBackToSettingsOnlyOnExplicitLaunch() {
        // The test package is the only installed Home candidate in this sandbox.
        app.packageManager.setComponentEnabledSetting(
            ComponentName(app, MainActivity::class.java),
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0,
        )
        assertNull(app.firstHomeRequest(home))
        assertNull(app.firstHomeRequest(Intent(Intent.ACTION_VIEW)))
        assertEquals(Settings.ACTION_HOME_SETTINGS, app.firstHomeRequest(icon)?.action)
        assertNull(app.firstHomeRequest(icon))
    }
}
