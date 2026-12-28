package dev.klauncher.catalog

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

internal data class WorkProfile(val user: UserHandle, val serial: Long)

internal fun workSerial(id: String): Long? {
    val serial = id.removePrefix(WORK_PREFIX).substringBefore(':').toLongOrNull() ?: return null
    return serial.takeIf { it >= 0 && id.startsWith("$WORK_PREFIX$it:") }
}

internal fun Context.workProfiles(launcher: LauncherApps): List<WorkProfile> {
    val users = getSystemService(UserManager::class.java) ?: return emptyList()
    val profiles = try { launcher.profiles.orEmpty() } catch (_: RuntimeException) { return emptyList() }
    return profiles.mapNotNull { user ->
        if (user == Process.myUserHandle()) return@mapNotNull null
        try {
            // Private space arrived with Android 15. Allow only a positively identified
            // managed profile there, even if the launcher can see additional profile types.
            if (Build.VERSION.SDK_INT >= 35 &&
                launcher.getLauncherUserInfo(user)?.userType != UserManager.USER_TYPE_PROFILE_MANAGED
            ) return@mapNotNull null
            if (!users.isUserUnlocked(user) || users.isQuietModeEnabled(user)) return@mapNotNull null
            val serial = users.getSerialNumberForUser(user)
            if (serial < 0 || users.getUserForSerialNumber(serial) != user) null else WorkProfile(user, serial)
        } catch (_: RuntimeException) {
            null // No access, or the profile was removed mid-query.
        }
    }
}

internal fun Context.workApps(): List<LaunchApp> {
    val launcher = getSystemService(LauncherApps::class.java) ?: return emptyList()
    return workProfiles(launcher).flatMap { (user, serial) ->
        val activities = try {
            launcher.getActivityList(null, user).orEmpty()
        } catch (_: RuntimeException) {
            return@flatMap emptyList()
        }
        activities.mapNotNull { info ->
            try {
                val component = info.componentName
                if (info.user != user || component.packageName == packageName) return@mapNotNull null
                if (Build.VERSION.SDK_INT >= 31) {
                    val activity = info.activityInfo
                    val permission = activity.permission
                    if (!activity.exported || (permission != null &&
                        checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)) return@mapNotNull null
                }
                val name = info.label.toString().trim().ifBlank { component.packageName }
                LaunchApp("$WORK_PREFIX$serial:${component.flattenToString()}", WORK_BADGE + name,
                    component.packageName, originalLabel = name)
            } catch (_: RuntimeException) {
                null // The package may have vanished during label lookup.
            }
        }
    }
}
