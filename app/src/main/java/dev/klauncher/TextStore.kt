package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit
import java.util.UUID
import org.json.JSONObject

internal const val SHELF_CAPACITY = 100
internal const val SAVED_TEXT_LIMIT = 4096

private fun String.searchKey() = lowercase().replace('ё', 'е')
private val spaces = Regex("\\s+")

internal data class SavedText(
    val id: String = UUID.randomUUID().toString(), val text: String, val pinned: Boolean = false,
    val modified: Long = 0,
) {
    val searchable = text.searchKey()
}

private val newestFirst = compareByDescending<SavedText> { it.pinned }.thenByDescending { it.modified }

private fun textProblem(text: String): String? = when {
    text.length > SAVED_TEXT_LIMIT -> "Не сохранено: максимум $SAVED_TEXT_LIMIT знаков"
    text.isBlank() -> "Нужен непустой текст"
    !Charsets.UTF_8.newEncoder().canEncode(text) -> "Не удалось прочитать текст целиком"
    else -> null
}

/** Private, backup-excluded preferences. One key per record so a bad entry cannot lose its neighbours. */
internal class TextStore(context: Context, kind: ToolKind) {
    private val prefs = context.getSharedPreferences(when (kind) {
        ToolKind.NOTE -> "local_notes"
        ToolKind.CLIP -> "saved_clips"
        else -> error("Not a text collection")
    }, Context.MODE_PRIVATE)

    private var items by mutableStateOf(prefs.all.mapNotNull { (id, raw) ->
        if (id.isBlank() || raw !is String) return@mapNotNull null
        runCatching {
            val obj = JSONObject(raw)
            val text = obj.get("text") as String
            val time = obj.getLong("modified")
            if (textProblem(text) == null && time in 1L..253402300799999L)
                SavedText(id, text, obj.getBoolean("pinned"), time) else null
        }.getOrNull()
    }.sortedWith(newestFirst))

    fun matches(filter: String): List<SavedText> {
        if (filter.isBlank()) return items
        val terms = filter.trim().searchKey().split(spaces).distinct()
        return items.filter { row -> terms.all { it in row.searchable } }
    }

    /** Never evict an earlier entry or persist a prefix of a long paste. */
    fun save(item: SavedText): String? {
        textProblem(item.text)?.let { return it }
        val old = items.find { it.id == item.id }
        if (old == null && items.size >= SHELF_CAPACITY) return "Уже $SHELF_CAPACITY записей. Сначала удали ненужную."
        // Keep rapid edits in order even when the clock reads the same millisecond. Pinning is not an edit.
        val time = if (old?.text == item.text) old.modified
            else maxOf(System.currentTimeMillis(), (items.maxOfOrNull { it.modified } ?: 0L) + 1)
        val raw = JSONObject().put("text", item.text).put("pinned", item.pinned).put("modified", time)
        prefs.edit { putString(item.id, raw.toString()) }
        items = (items.filterNot { it.id == item.id } + item.copy(modified = time)).sortedWith(newestFirst)
        return null
    }

    fun remove(item: SavedText) {
        prefs.edit { remove(item.id) }
        items = items.filterNot { it.id == item.id }
    }
}
