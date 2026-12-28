package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import dev.klauncher.catalog.AppSearch
import dev.klauncher.catalog.LaunchApp

internal enum class LibraryTab(val title: String) {
    ALL("Все"), FAVORITES("★"), RECENT("Недавние"), FOLDERS("Папки"), HIDDEN("Скрытые"),
}

internal enum class LibraryField(val title: String, val limit: Int) {
    FILTER("Поиск", 512), NAME("Название", NAME_LIMIT), ALIASES("Псевдонимы", ALIASES_LIMIT),
    FOLDER("Папка", FOLDER_LIMIT),
}

internal enum class LibraryAction(val letter: Char, val title: String) {
    STAR('S', "В избранное"), HIDE('H', "Скрыть из поиска"), NAME('N', "Название"),
    ALIASES('A', "Псевдонимы"), FOLDER('G', "Папка"), OPEN('O', "Открыть"),
}

internal class LibraryPanel(context: Context, private val ui: Launcher) {
    private val store = LibraryStore(context)
    fun visible(apps: List<LaunchApp>) = store.visible(apps)
    fun decorate(app: LaunchApp) = store.decorate(app)
    fun isHidden(id: String) = store.item(id).hidden
    fun launched(app: LaunchApp) = store.launched(app)
    fun item(app: LaunchApp) = store.item(app.id)

    var tab by mutableStateOf(LibraryTab.ALL); private set
    var folder by mutableStateOf<String?>(null); private set
    var filter by mutableStateOf(""); private set
    var clearing by mutableStateOf(false); private set
    var field by mutableStateOf<LibraryField?>(null); private set
    var draft by mutableStateOf(""); private set
    var problem by mutableStateOf(""); private set
    var actionIndex by mutableIntStateOf(0); private set
    private var position by mutableIntStateOf(0)
    private var targetId by mutableStateOf<String?>(null)
    val managing get() = targetId != null
    val editing get() = this.field != null && (!managing || target != null)
    val listingFolders get() = tab == LibraryTab.FOLDERS && folder == null
    val canClear get() = tab == LibraryTab.RECENT && !managing && store.hasRecent
    // Never keep a stale app or switch an open editor to its neighbour after a profile refresh.
    val target by derivedStateOf {
        targetId?.let { id -> ui.allApps.firstOrNull { it.id == id }?.let(::decorate) }
    }
    private val organized by derivedStateOf { visible(ui.allApps) }
    val folders by derivedStateOf {
        organized.map { item(it).folder }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
            .entries.sortedBy { it.key.lowercase() }
    }
    val rows by derivedStateOf {
        val apps = when (tab) {
            LibraryTab.ALL -> organized
            LibraryTab.FAVORITES -> organized.filter { it.favorite }
            LibraryTab.RECENT -> store.recentApps(organized)
            LibraryTab.FOLDERS -> organized.filter { item(it).folder == folder }
            LibraryTab.HIDDEN -> ui.allApps.filter { isHidden(it.id) }.map(::decorate).sortedWith(AppSearch.byName)
        }
        val query = if (field == LibraryField.FILTER) draft else filter
        if (query.length > LibraryField.FILTER.limit) emptyList() else AppSearch.find(apps, query)
    }
    val size get() = if (listingFolders) folders.size else rows.size
    val index get() = if (this.field == LibraryField.FILTER) 0 else minOf(position, (size - 1).coerceAtLeast(0))

    fun open(app: LaunchApp? = null) {
        close()
        if (app != null) {
            if (isHidden(app.id)) tab = LibraryTab.HIDDEN
            targetId = app.id
            focus(app.id)
        }
    }

    fun close() {
        endEdit()
        clearing = false
        targetId = null
        actionIndex = 0
        switchTo(LibraryTab.ALL)
    }

    fun back(): Boolean {
        when {
            clearing -> clearing = false
            managing && target == null -> { endEdit(); targetId = null }
            field != null -> endEdit()
            managing -> targetId = null
            filter.isNotEmpty() -> { filter = ""; position = 0 }
            folder != null -> {
                position = folders.indexOfFirst { it.key == folder }.coerceAtLeast(0)
                folder = null
            }
            else -> return false
        }
        return true
    }

    fun move(delta: Int): Boolean {
        if (editing) return false
        if (clearing) return true
        if (managing) actionIndex = (actionIndex + delta).mod(LibraryAction.entries.size)
        else position = (index + delta).mod(size.coerceAtLeast(1))
        return true
    }

    fun tab(delta: Int) {
        if (editing || clearing) return
        if (managing) move(delta)
        else switchTo(LibraryTab.entries[(tab.ordinal + delta).mod(LibraryTab.entries.size)])
    }

    fun switchTo(value: LibraryTab) {
        tab = value
        folder = null
        filter = ""
        position = 0
    }

    fun enter() {
        if (ui.page != Page.LIBRARY) return
        when {
            clearing -> {
                store.clearRecents()
                clearing = false
                filter = ""
                position = 0
                ui.message("Список недавних очищен")
            }
            field != null -> saveField()
            managing -> act(LibraryAction.entries[actionIndex])
            listingFolders -> folders.getOrNull(index)?.let { chooseFolder(it.key) }
            else -> rows.getOrNull(index)?.let(::choose)
        }
    }

    fun key(letter: Char): Boolean {
        if (editing || clearing || ui.page != Page.LIBRARY) return false
        when (val key = letter.uppercaseChar()) {
            'J' -> return move(1)
            'K' -> return move(-1)
            ' ' -> enter()
            'T' -> tab(1)
            'C' -> if (canClear) clearing = true else return false
            'F' -> if (!managing && !listingFolders) edit(LibraryField.FILTER, filter) else return false
            else -> act(LibraryAction.entries.firstOrNull { it.letter == key } ?: return false)
        }
        return true
    }

    fun chooseFolder(name: String) {
        if (!listingFolders || folders.none { it.key == name }) return
        folder = name
        position = 0
    }

    fun choose(app: LaunchApp) {
        if (clearing || managing || ui.page != Page.LIBRARY) return
        if (field == LibraryField.FILTER) saveField()
        if (editing || rows.none { it.id == app.id }) return
        focus(app.id)
        targetId = app.id
        actionIndex = 0
    }

    fun act(action: LibraryAction) {
        if (ui.page != Page.LIBRARY || clearing || editing || listingFolders) return
        val app = (if (managing) target else rows.getOrNull(index)) ?: return
        val meta = item(app)
        if (managing) actionIndex = action.ordinal
        when (action) {
            LibraryAction.STAR -> save(app, meta.copy(favorite = !meta.favorite))
            LibraryAction.HIDE -> save(app, meta.copy(hidden = !meta.hidden))
            LibraryAction.OPEN -> ui.launchFromLibrary(app)
            else -> {
                targetId = app.id
                actionIndex = action.ordinal
                when (action) {
                    LibraryAction.NAME -> edit(LibraryField.NAME, meta.name)
                    LibraryAction.ALIASES -> edit(LibraryField.ALIASES, meta.aliases.joinToString())
                    LibraryAction.FOLDER -> edit(LibraryField.FOLDER, meta.folder)
                    else -> Unit
                }
            }
        }
    }

    private fun focus(id: String) {
        position = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: index
    }

    private fun edit(value: LibraryField, text: String) {
        field = value
        draft = text
        problem = ""
    }

    private fun endEdit() {
        field = null
        draft = ""
        problem = ""
    }

    fun change(value: String) {
        val current = field ?: return
        draft = value
        problem = libraryProblem(value, current.limit).orEmpty()
    }

    private fun saveField() {
        val current = field ?: return
        libraryProblem(draft, current.limit)?.let { problem = it; return }
        val value = draft.trim()
        if (current == LibraryField.FILTER) {
            filter = value
            position = 0
            return endEdit()
        }
        val app = target ?: return
        val meta = item(app)
        save(app, when (current) {
            LibraryField.NAME -> meta.copy(name = value)
            LibraryField.ALIASES -> meta.copy(aliases = libraryAliases(value))
            LibraryField.FOLDER -> meta.copy(folder = folders.firstOrNull { it.key.equals(value, true) }?.key ?: value)
            LibraryField.FILTER -> return
        })
    }

    private fun save(app: LaunchApp, next: LibraryItem) {
        store.save(app.id, next)?.let { problem = it; return }
        endEdit()
        ui.libraryChanged()
        focus(app.id)
    }
}
