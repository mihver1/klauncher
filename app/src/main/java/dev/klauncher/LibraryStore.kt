package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit
import dev.klauncher.catalog.AppSearch
import dev.klauncher.catalog.LaunchApp
import dev.klauncher.catalog.WORK_BADGE
import org.json.JSONArray
import org.json.JSONObject

internal const val RECENT_LIMIT = 20
internal const val NAME_LIMIT = 64
internal const val FOLDER_LIMIT = 40
internal const val ALIASES_LIMIT = 256
private const val ENTRY = "entry:"
private const val RECENTS = "recents"

internal fun libraryAliases(text: String) = text.split(',', ';').map { it.trim() }
    .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

internal fun libraryProblem(value: String, limit: Int): String? = when {
    value.length > limit -> "Сократи до $limit знаков"
    value.any { it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' } ||
        !Charsets.UTF_8.newEncoder().canEncode(value) -> "Нужна одна строка без управляющих символов"
    else -> null
}

internal data class LibraryItem(
    val favorite: Boolean = false,
    val hidden: Boolean = false,
    val name: String = "",
    val aliases: List<String> = emptyList(),
    val folder: String = "",
) {
    fun problem(): String? = libraryProblem(name, NAME_LIMIT) ?: libraryProblem(folder, FOLDER_LIMIT)
        ?: libraryProblem(aliases.joinToString(), ALIASES_LIMIT) ?: when {
            aliases.size > 8 || aliases.any { it.length > NAME_LIMIT } -> "До 8 псевдонимов по $NAME_LIMIT знака"
            aliases != libraryAliases(aliases.joinToString()) -> "Проверь псевдонимы"
            else -> null
        }

    fun encode(): String = JSONObject().put("favorite", favorite).put("hidden", hidden)
        .put("name", name).put("aliases", aliases.joinToString()).put("folder", folder).toString()

    companion object {
        fun decode(raw: String): LibraryItem? = runCatching {
            val obj = JSONObject(raw)
            LibraryItem(obj.get("favorite") as Boolean, obj.get("hidden") as Boolean, obj.get("name") as String,
                libraryAliases(obj.get("aliases") as String), obj.get("folder") as String)
                .takeIf { it.problem() == null }
        }.getOrNull()
    }
}

/** Device-local metadata only. Neither original labels nor a device-wide usage log are persisted. */
internal class LibraryStore(context: Context) {
    private val prefs = context.getSharedPreferences("local_library", Context.MODE_PRIVATE)
    private val empty = LibraryItem()
    private var items by mutableStateOf(prefs.all.mapNotNull { (key, raw) ->
        if (!key.startsWith(ENTRY) || raw !is String) return@mapNotNull null
        val item = LibraryItem.decode(raw) ?: return@mapNotNull null
        key.removePrefix(ENTRY) to item
    }.toMap())
    private var recent by mutableStateOf(runCatching {
        val ids = JSONArray(prefs.getString(RECENTS, null) ?: "[]")
        List(minOf(RECENT_LIMIT, ids.length())) { ids.get(it) as String }.distinct()
    }.getOrDefault(emptyList()))
    val hasRecent get() = recent.isNotEmpty()

    fun item(id: String) = items[id] ?: empty

    fun save(id: String, item: LibraryItem): String? {
        item.problem()?.let { return it }
        val next = if (item.hidden) recent - id else recent
        prefs.edit {
            if (item == empty) remove(ENTRY + id) else putString(ENTRY + id, item.encode())
            if (next != recent) putString(RECENTS, JSONArray(next).toString())
        }
        recent = next
        items = if (item == empty) items - id else items + (id to item)
        return null
    }

    fun decorate(app: LaunchApp): LaunchApp {
        val meta = items[app.id] ?: return app
        val title = meta.name.ifEmpty { app.originalLabel }
        return app.copy(label = if (app.isWork) WORK_BADGE + title else title,
            aliases = meta.aliases, favorite = meta.favorite)
    }

    fun visible(apps: List<LaunchApp>) = apps.filterNot { item(it.id).hidden }
        .map(::decorate).sortedWith(AppSearch.byName)

    /** Called only after KLauncher itself successfully opened a catalog app. */
    fun launched(app: LaunchApp) {
        if (item(app.id).hidden || recent.firstOrNull() == app.id) return
        recent = (listOf(app.id) + (recent - app.id)).take(RECENT_LIMIT)
        prefs.edit { putString(RECENTS, JSONArray(recent).toString()) }
    }

    fun recentApps(visible: List<LaunchApp>): List<LaunchApp> {
        val available = visible.associateBy { it.id }
        return recent.mapNotNull { available[it] }.filterNot { item(it.id).hidden }
    }

    fun clearRecents() {
        recent = emptyList()
        prefs.edit { remove(RECENTS) }
    }
}
