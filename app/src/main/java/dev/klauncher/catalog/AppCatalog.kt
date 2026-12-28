package dev.klauncher.catalog

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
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
        pm.queryIntentActivities(main, 0).asSequence()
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
            .distinctBy { it.id }
            .sortedWith(AppSearch.byName)
            .toList()
    }

    fun launch(context: Context, app: LaunchApp): Boolean {
        val component = ComponentName.unflattenFromString(app.id) ?: return false
        if (component.packageName != app.packageName || app.packageName == owner.packageName) return false
        val intent = Intent.makeMainActivity(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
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
