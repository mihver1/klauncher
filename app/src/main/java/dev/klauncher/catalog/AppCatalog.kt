package dev.klauncher.catalog

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.provider.Settings
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun bindingsJson(values: Map<Char, String>) = JSONObject().apply {
    for ((letter, id) in values) put(letter.toString(), id)
}

class AppCatalog(context: Context) {
    private val owner = context.applicationContext
    private val shortcuts = owner.getSharedPreferences("dashboard", Context.MODE_PRIVATE)

    suspend fun load(): List<LaunchApp> = withContext(Dispatchers.IO) {
        val pm = owner.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") // The int overload also works before API 33.
        val personal = pm.queryIntentActivities(main, 0).asSequence()
            .mapNotNull { match ->
                val activity = match.activityInfo ?: return@mapNotNull null
                val packageName = activity.packageName
                if (!activity.exported || packageName == owner.packageName) return@mapNotNull null
                val permission = activity.permission
                if (permission != null && owner.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    return@mapNotNull null
                }
                val label = try {
                    match.loadLabel(pm)?.toString()?.trim()
                } catch (_: Resources.NotFoundException) {
                    // The package may disappear while its label is being resolved.
                    return@mapNotNull null
                }
                val id = ComponentName(packageName, activity.name).flattenToString()
                LaunchApp(id, label.orEmpty().ifBlank { packageName }, packageName)
            }
        (personal + owner.workApps())
            .distinctBy { it.id }
            .sortedWith(AppSearch.byName)
            .toList()
    }

    fun launch(context: Context, app: LaunchApp) = open(context, app, details = false)

    fun details(context: Context, app: LaunchApp) = open(context, app, details = true)

    /** A cached launcher entry can outlive its package or work session. Check before other macro steps. */
    fun available(app: LaunchApp): Boolean {
        val serial = if (app.isWork) workSerial(app.id) ?: return false else null
        val id = if (serial == null) app.id else app.id.removePrefix("$WORK_PREFIX$serial:")
        val component = ComponentName.unflattenFromString(id) ?: return false
        if (component.packageName != app.packageName || app.packageName == owner.packageName) return false
        return try {
            if (serial != null) {
                val launcher = owner.getSystemService(LauncherApps::class.java) ?: return false
                workUser(launcher, serial, component) != null
            } else {
                val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
                @Suppress("DEPRECATION")
                owner.packageManager.queryIntentActivities(main, 0).any { match ->
                    val info = match.activityInfo ?: return@any false
                    info.exported && info.packageName == component.packageName && info.name == component.className &&
                        (info.permission == null || owner.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)
                }
            }
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun workUser(launcher: LauncherApps, serial: Long, component: ComponentName): android.os.UserHandle? {
        val user = owner.workProfiles(launcher).singleOrNull { it.serial == serial }?.user ?: return null
        val present = launcher.getActivityList(component.packageName, user).any {
            it.user == user && it.componentName == component
        }
        return if (present) user else null
    }

    private fun open(context: Context, app: LaunchApp, details: Boolean): Boolean {
        val serial = if (app.isWork) workSerial(app.id) ?: return false else null
        val target = if (serial == null) app.id else app.id.removePrefix("$WORK_PREFIX$serial:")
        if (':' in target || target.count { it == '/' } != 1) return false
        val component = ComponentName.unflattenFromString(target) ?: return false
        if (component.packageName != app.packageName || app.packageName == owner.packageName) return false
        return try {
            if (serial != null) {
                // Re-resolve the serial on every launch. A numeric UserHandle can be recycled.
                val launcher = owner.getSystemService(LauncherApps::class.java) ?: return false
                val user = workUser(launcher, serial, component) ?: return false
                if (details) launcher.startAppDetailsActivity(component, user, null, null)
                else launcher.startMainActivity(component, user, null, null)
            } else {
                val intent = if (details) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", app.packageName, null))
                else Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            true
        } catch (_: RuntimeException) {
            // The activity, profile or launcher role may have disappeared. Never retry as another user.
            false
        }
    }

    // Resolve IDs against the current catalog; an update may hide an app temporarily.
    fun bindings(): Map<Char, String> = buildMap {
        // Migrate the entire 0.6 map on first edit or restore. Even {} replaces every legacy key.
        val raw = shortcuts.getString("bindings", null)
        val legacy = if (raw == null) owner.getSharedPreferences("launcher_shortcuts", Context.MODE_PRIVATE).all else null
        val saved = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        for (letter in 'A'..'Z') {
            val key = letter.toString()
            val id = (saved?.opt(key) ?: legacy?.get(key)) as? String ?: continue
            put(letter, id)
        }
    }

    /** [letter] comes from KEYCODE_A..KEYCODE_Z, not from the localized Unicode character. */
    fun bind(letter: Char, app: LaunchApp?) {
        if (letter !in 'A'..'Z' && letter !in 'a'..'z') return
        val next = bindingsJson(bindings()).put(letter.uppercaseChar().toString(), app?.id)
        shortcuts.edit { putString("bindings", next.toString()) }
    }
}
