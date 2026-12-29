package dev.klauncher

import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.compose.runtime.*

internal enum class ShelfAction(val letter: Char, val title: String) {
    COPY('C', "Копировать"), EDIT('E', "Изменить"), PIN('P', "Закрепить"), DELETE('D', "Удалить"),
}

internal class TextShelf(private val activity: MainActivity, private val ui: Launcher) {
    private val notes by lazy { TextStore(activity, ToolKind.NOTE) }
    private val clips by lazy { TextStore(activity, ToolKind.CLIP) }
    private val store get() = if (kind == ToolKind.NOTE) notes else clips
    var kind by mutableStateOf(ToolKind.NOTE); private set
    var filter by mutableStateOf(""); private set
    var query by mutableStateOf<String?>(null); private set
    var index by mutableIntStateOf(0); private set
    var reading by mutableStateOf(false); private set
    var scrollStep by mutableIntStateOf(0); private set
    var actionIndex by mutableIntStateOf(-1); private set
    var confirming by mutableStateOf(false); private set
    private var original: SavedText? = null
    var draft by mutableStateOf<String?>(null); private set
    var problem by mutableStateOf(""); private set
    val editing get() = !confirming && (draft != null || query != null)
    val rows by derivedStateOf { store.matches(query ?: filter) }
    val selected get() = rows.getOrNull(index)

    fun matches(kind: ToolKind, filter: String): List<SavedText> = when (kind) {
        ToolKind.NOTE -> notes.matches(filter)
        ToolKind.CLIP -> clips.matches(filter)
        else -> emptyList()
    }

    fun saveNote(text: String): String? = notes.save(SavedText(text = text))

    fun addNote(text: String) {
        saveNote(text)?.let { return ui.message(it) }
        ui.message("Заметка сохранена")
        ui.home()
    }

    fun open(kind: ToolKind, filter: String, selected: SavedText? = null) {
        close()
        if (kind != ToolKind.NOTE && kind != ToolKind.CLIP) return ui.home()
        this.kind = kind
        this.filter = filter.trim()
        if (selected != null) choose(selected)
    }

    fun close() {
        endEdit()
        query = null
        filter = ""
        index = 0
        actionIndex = -1
        confirming = false
        reading = false
    }

    fun back() {
        when {
            confirming -> confirming = false
            query != null -> query = null
            draft != null -> if (draft == original?.text.orEmpty()) endEdit() else confirming = true
            actionIndex >= 0 -> actionIndex = -1
            ui.backToSearch() -> Unit
            reading -> reading = false
            else -> ui.home()
        }
    }

    fun move(delta: Int): Boolean {
        when {
            editing -> return false
            confirming -> Unit
            actionIndex >= 0 -> actionIndex = (actionIndex + delta).mod(ShelfAction.entries.size)
            reading -> scrollStep += delta
            rows.isNotEmpty() -> index = (index + delta).mod(rows.size)
        }
        return true
    }

    fun enter() {
        when {
            confirming -> {
                confirming = false
                if (draft != null) return endEdit()
                store.remove(selected ?: return)
                index = index.coerceAtMost(rows.lastIndex.coerceAtLeast(0))
                reading = false
                ui.message("Удалено")
            }
            query != null -> applyFilter()
            draft != null -> {
                val text = draft ?: return
                save(original?.copy(text = text) ?: SavedText(text = text))
            }
            actionIndex >= 0 -> act(ShelfAction.entries[actionIndex])
            reading -> act(ShelfAction.COPY)
            else -> selected?.let { choose(it) }
        }
    }

    fun choose(item: SavedText, more: Boolean = false) {
        val at = rows.indexOfFirst { it.id == item.id }
        if (at < 0) return
        if (query != null) applyFilter()
        index = at
        scrollStep = 0
        if (more) actions() else reading = true
    }

    fun actions() {
        if (!editing && !confirming && selected != null) actionIndex = if (actionIndex < 0) 0 else -1
    }

    fun delete() = act(ShelfAction.DELETE)

    fun act(action: ShelfAction) {
        if (editing || confirming) return
        val item = selected ?: return
        actionIndex = -1
        when (action) {
            ShelfAction.COPY -> ui.copyText(item.text)
            ShelfAction.EDIT -> { original = item; draft = item.text }
            ShelfAction.PIN -> save(item.copy(pinned = !item.pinned), if (item.pinned) "Откреплено" else "Закреплено")
            ShelfAction.DELETE -> confirming = true
        }
    }

    fun key(letter: Char): Boolean {
        if (editing || confirming) return false
        val list = !reading && actionIndex < 0
        when {
            list && letter == 'N' -> draft = ""
            list && letter == 'F' -> query = filter
            list && letter == 'V' && kind == ToolKind.CLIP -> saveClipboard()
            else -> act(ShelfAction.entries.find { it.letter == letter } ?: return false)
        }
        return true
    }

    fun change(value: String) {
        if (query != null) {
            if (value.length > 512) return ui.message("Запрос длиннее 512 знаков")
            query = value
        } else if (draft != null) {
            draft = value
            problem = if (value.length > SAVED_TEXT_LIMIT) "Сократи текст до $SAVED_TEXT_LIMIT знаков" else ""
        }
    }

    private fun applyFilter() {
        filter = query.orEmpty().trim()
        query = null
        index = 0
    }

    private fun endEdit() {
        original = null
        draft = null
        problem = ""
    }

    private fun save(item: SavedText, message: String = "Сохранено") {
        val error = store.save(item)
        if (error != null) {
            if (draft != null) problem = error else ui.message(error)
            return
        }
        endEdit()
        focus(item.id)
        ui.message(message)
    }

    private fun focus(id: String) {
        // Editing can change the sort order or remove the only match for this filter.
        if (rows.none { it.id == id }) filter = ""
        index = rows.indexOfFirst { it.id == id }.coerceAtLeast(0)
    }

    /** Only the explicit V action reaches the system clipboard. Never resolve external data. */
    private fun saveClipboard() {
        val text = try {
            val clip = activity.getSystemService(ClipboardManager::class.java)?.primaryClip
                ?: return ui.message("Буфер пуст или недоступен")
            // This key also works before ClipDescription.EXTRA_IS_SENSITIVE was public (API 33).
            if (clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
                return ui.message("Конфиденциальный текст не сохраняется")
            if (clip.itemCount != 1 || !clip.description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN))
                return ui.message("Можно сохранить только один текстовый фрагмент")
            val item = clip.getItemAt(0)
            if (item.uri != null || item.intent != null || item.text == null)
                return ui.message("В буфере нет обычного текста")
            item.text.toString()
        } catch (_: RuntimeException) {
            return ui.message("Не удалось прочитать буфер обмена")
        }
        val existing = clips.matches("").find { it.text == text }
        if (existing == null) save(SavedText(text = text)) else {
            focus(existing.id)
            ui.message("Уже сохранено")
        }
    }
}
