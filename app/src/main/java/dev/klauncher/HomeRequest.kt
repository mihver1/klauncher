package dev.klauncher

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit

/** Only a deliberate launch from the app list should trigger the one-time system picker. */
internal fun Context.firstHomeRequest(source: Intent): Intent? {
    if (source.action != Intent.ACTION_MAIN || !source.hasCategory(Intent.CATEGORY_LAUNCHER) ||
        source.hasCategory(Intent.CATEGORY_HOME)) return null
    val prefs = getSharedPreferences("setup", Context.MODE_PRIVATE)
    if (prefs.getBoolean("homeOffered", false)) return null
    // Record the offer, never the answer. The system owns the role and the user can decline.
    prefs.edit { putBoolean("homeOffered", true) }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val roles = getSystemService(RoleManager::class.java)
        if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
            if (roles.isRoleHeld(RoleManager.ROLE_HOME)) return null
            return roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
        }
    }
    // Android 8/9 and devices without the role API use the default-apps page.
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val current = packageManager.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
    return if (current?.activityInfo?.packageName == packageName) null else Intent(Settings.ACTION_HOME_SETTINGS)
}
