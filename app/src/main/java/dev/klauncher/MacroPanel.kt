package dev.klauncher

import androidx.compose.runtime.*
import dev.klauncher.catalog.AppSearch

internal enum class MacroPane { LIST, REVIEW, EDIT, STEP, KIND, PICK, NAME, VALUE, FILTER, BIND, REPLACE, DELETE, DISCARD }

/** The editor only changes a draft. Selection, preview, save and assignment never execute a step. */
internal class MacroPanel(activity: MainActivity, private val ui: Launcher, private val index: () -> SearchIndex) {
    val store = MacroStore(activity)
    private val runner = MacroRunner(activity, ui)
    val items get() = store.items
    var pane by mutableStateOf(MacroPane.LIST); private set
    var cursor by mutableIntStateOf(0); private set
    var problem by mutableStateOf(""); private set
    var draft by mutableStateOf(Macro()); private set
    var kind by mutableStateOf(MacroKind.PROFILE); private set
    var text by mutableStateOf(""); private set
    var filter by mutableStateOf(""); private set
    var shift by mutableStateOf(false); private set
    var slot by mutableStateOf<HoldSlot?>(null); private set
    private var step by mutableIntStateOf(-1)
    private var fromKind = false
    var pending by mutableStateOf<HoldSlot?>(null); private set
    private val original get() = items.find { it.id == draft.id }
    private val current get() = draft.steps.getOrNull(step)
    val editing get() = pane == MacroPane.NAME || pane == MacroPane.VALUE || pane == MacroPane.FILTER
    val rows by derivedStateOf { options() }
    private val action get() = HoldAction(HoldKind.MACRO, draft.id)
    private fun app(id: String) = (index().target(id) as? Entry.App)?.app

    private val names by derivedStateOf { items.map { Entry.Sequence(it.id, it.name) }.associateBy { it.index.id } }

    fun matches(query: String): List<Entry.Sequence> {
        val entries = names
        if (entries.isEmpty()) return emptyList()
        return AppSearch.find(entries.values.map { it.index }, query).map { entries.getValue(it.id) }
    }

    fun summary(macro: Macro): String = "${macro.steps.size} · " + macro.steps.joinToString(" → ") { it.kind.title }

    fun open(forKey: HoldSlot? = null) {
        close()
        pending = forKey
    }

    fun close() {
        pending = null
        slot = null
        shift = false
        step = -1
        filter = ""
        draft = Macro()
        show(MacroPane.LIST)
    }

    private fun show(page: MacroPane, position: Int = 0, input: String = "") {
        pane = page
        cursor = position.coerceAtLeast(0)
        text = input
        problem = ""
    }

    fun review(id: String) {
        if (ui.page != Page.MACROS) return
        draft = items.find { it.id == id } ?: return close()
        pending = null
        show(MacroPane.REVIEW)
    }

    private fun create(template: Boolean) {
        if (items.size >= MAX_MACROS) { problem = "Лимит: $MAX_MACROS макроса"; return }
        if (template) {
            val name = generateSequence(1) { it + 1 }.map { if (it == 1) "Фокус" else "Фокус $it" }
                .first { title -> items.none { it.name.equals(title, true) } }
            draft = Macro(name = name, steps = listOf(
                MacroStep(MacroKind.PROFILE, LauncherProfile.WORK.name), MacroStep(MacroKind.MASK),
                MacroStep(MacroKind.TIMER, "25м Фокус"), MacroStep(MacroKind.OPEN, Command.NOTES.name),
            ))
            show(MacroPane.EDIT)
        } else {
            draft = Macro()
            show(MacroPane.NAME)
        }
    }

    private fun save() {
        store.save(draft)?.let { problem = it; return }
        val target = pending
        review(draft.id)
        if (target == null) ui.message("Макрос сохранён") else assign(target)
    }

    fun bindFromPicker(id: String, target: HoldSlot) {
        if (ui.page != Page.POWER || ui.slot != target || items.none { it.id == id }) return
        ui.showMacros()
        review(id)
        assign(target)
    }

    private fun assign(target: HoldSlot) {
        val old = ui.holds[target]
        when {
            old?.kind == HoldKind.PROFILE -> problem = "${target.title} переключает профили. Выбери другую клавишу"
            old != null && old != action && pane != MacroPane.REPLACE -> {
                slot = target
                show(MacroPane.REPLACE)
            }
            else -> {
                ui.holds.save(target, action)
                ui.message("${ui.profiles.active.title} · ${target.title} · ${draft.name}")
                ui.home()
            }
        }
    }

    fun run(id: String) {
        if (ui.page != Page.HOME && !(ui.page == Page.MACROS && pane == MacroPane.REVIEW && draft.id == id)) return
        val macro = items.find { it.id == id } ?: return ui.message("Макрос недоступен. Измени назначение через Alt")
        val paused = ui.profiles.automatic && macro.steps.any { it.kind == MacroKind.PROFILE }
        val failure = runner.execute(macro, ::app)
        if (failure != null) {
            if (ui.page != Page.MACROS) ui.showMacros()
            review(id)
            problem = failure
        } else {
            val result = if (paused) "Автовыбор выключен" else "Выполнено: ${macro.steps.size}"
            ui.message("${macro.name} · $result")
        }
    }

    private fun add() {
        if (draft.steps.size >= MAX_MACRO_STEPS) { problem = "Не больше $MAX_MACRO_STEPS шагов"; return }
        step = -1
        show(MacroPane.KIND)
    }

    private fun configure(type: MacroKind, choosing: Boolean) {
        kind = type
        fromKind = choosing
        filter = ""
        val value = current?.takeIf { it.kind == type }?.value.orEmpty()
        when (type) {
            MacroKind.MASK -> put(MacroStep(type))
            MacroKind.PROFILE, MacroKind.APP, MacroKind.OPEN -> show(MacroPane.PICK)
            else -> show(MacroPane.VALUE, input = value)
        }
    }

    private fun put(next: MacroStep) {
        next.error()?.let { problem = it; return }
        val steps = draft.steps.toMutableList()
        if (current != null) steps.removeAt(step)
        // Inserting another action never dislodges an existing final destination.
        val end = if (steps.lastOrNull()?.kind?.terminal == true) steps.size - 1 else steps.size
        step = if (step < 0 || next.kind.terminal) end else step.coerceAtMost(end)
        steps.add(step, next)
        draft = draft.copy(steps = steps)
        show(MacroPane.EDIT, step + 1)
    }

    private fun reorder(delta: Int) {
        val other = step + delta
        val steps = draft.steps.toMutableList()
        if (other !in steps.indices || steps[step].kind.terminal || steps[other].kind.terminal) return
        steps.add(other, steps.removeAt(step))
        draft = draft.copy(steps = steps)
        step = other
        show(MacroPane.EDIT, step + 1)
    }

    fun change(input: String) {
        if (ui.page != Page.MACROS || !editing) return
        // Do not keep a truncated URL or silently arm an older value after a large paste.
        text = if (input.length > 2048) "" else input
        problem = if (input.length > 2048) "Слишком длинное значение. Введи заново" else ""
    }

    private fun accept() {
        if (text.isEmpty() && problem.isNotEmpty()) return
        val clean = text.trim()
        when (pane) {
            MacroPane.NAME -> {
                val next = draft.copy(name = clean)
                val error = next.nameError()
                if (error != null) { problem = error; return }
                draft = next
                show(MacroPane.EDIT, if (draft.steps.isEmpty()) 1 else 0)
            }
            MacroPane.VALUE -> {
                val value = when (kind) {
                    MacroKind.SITE -> smartTarget(clean)?.takeIf { it.kind == TargetKind.WEB }?.value ?: clean
                    MacroKind.NOTE -> text
                    else -> clean
                }
                put(MacroStep(kind, value))
            }
            MacroPane.FILTER -> { filter = clean; show(MacroPane.PICK) }
            else -> Unit
        }
    }

    fun back() {
        if (ui.page != Page.MACROS) return
        when (pane) {
            MacroPane.LIST -> ui.home()
            MacroPane.REVIEW -> show(MacroPane.LIST, items.indexOfFirst { it.id == draft.id })
            MacroPane.EDIT -> if (draft != original) show(MacroPane.DISCARD) else review(draft.id)
            MacroPane.NAME -> if (draft.name.isEmpty()) show(MacroPane.LIST) else show(MacroPane.EDIT)
            MacroPane.STEP -> show(MacroPane.EDIT, step + 1)
            MacroPane.KIND -> if (step < 0) show(MacroPane.EDIT, draft.steps.size + 1) else show(MacroPane.STEP)
            MacroPane.PICK, MacroPane.VALUE -> if (fromKind) show(MacroPane.KIND) else show(MacroPane.STEP)
            MacroPane.FILTER -> show(MacroPane.PICK)
            MacroPane.DELETE, MacroPane.BIND, MacroPane.REPLACE -> review(draft.id)
            MacroPane.DISCARD -> show(MacroPane.EDIT)
        }
    }

    fun move(delta: Int): Boolean {
        if (editing) return false
        cursor = (cursor + delta).mod(rows.size.coerceAtLeast(1))
        return true
    }

    fun tab(delta: Int) {
        if (pane == MacroPane.BIND) shift = !shift else move(delta)
    }

    fun key(letter: Char, shifted: Boolean = false): Boolean {
        if (ui.page != Page.MACROS || editing) return false
        when {
            pane == MacroPane.BIND && letter in 'A'..'Z' -> assign(HoldSlot(letter, shift || shifted))
            letter == 'J' -> return move(1)
            letter == 'K' -> return move(-1)
            pane == MacroPane.LIST && letter == 'N' -> create(false)
            pane == MacroPane.LIST && letter == 'F' -> create(true)
            pane == MacroPane.EDIT && letter == 'A' -> add()
            pane == MacroPane.EDIT && letter == 'S' -> save()
            pane == MacroPane.REVIEW && letter == 'R' -> run(draft.id)
            pane == MacroPane.REVIEW && letter == 'E' -> show(MacroPane.EDIT)
            pane == MacroPane.REVIEW && letter == 'D' -> show(MacroPane.DELETE)
            pane == MacroPane.REVIEW && letter == 'B' -> { shift = false; show(MacroPane.BIND) }
            pane == MacroPane.PICK && kind == MacroKind.APP && letter == 'F' -> show(MacroPane.FILTER, input = filter)
            letter == ' ' -> enter()
            else -> return false
        }
        return true
    }

    fun enter() {
        if (ui.page != Page.MACROS) return
        when {
            editing -> accept()
            pane == MacroPane.DELETE -> {
                ui.holds.clearMacro(draft.id)
                store.remove(draft.id)
                close()
                ui.message("Макрос и его назначения удалены")
            }
            pane == MacroPane.REPLACE -> slot?.let(::assign)
            pane == MacroPane.DISCARD -> if (original == null) show(MacroPane.LIST) else review(draft.id)
            else -> rows.getOrNull(cursor)?.activate?.invoke()
        }
    }

    fun pick(page: MacroPane, index: Int, choice: Choice) {
        if (ui.page != Page.MACROS || pane != page || rows.getOrNull(index) !== choice) return
        cursor = index
        choice.activate()
    }

    val bindingLabel: String get() {
        val keys = ui.holds.values.filterValues { it == action }.keys.joinToString { it.title }
        return "${ui.profiles.active.title} · ${keys.ifEmpty { "Нет клавиши" }}"
    }

    private fun detail(item: MacroStep) = when (item.kind) {
        MacroKind.PROFILE -> LauncherProfile.valueOf(item.value).title + " · Автовыбор выключится"
        MacroKind.MASK -> "Текст останется скрытым"
        MacroKind.APP -> app(item.value)?.label ?: "Недоступно"
        MacroKind.OPEN -> Command.valueOf(item.value).title
        else -> item.value
    }

    private fun options(): List<Choice> = buildList {
        when (pane) {
            MacroPane.LIST -> {
                if (pending == null) for (item in items) add(Choice(item.name, summary(item)) { review(item.id) })
                add(Choice("Новый макрос", "Собрать от 2 до $MAX_MACRO_STEPS шагов", "N") { create(false) })
                add(Choice("Пример · Фокус", "Работа → скрыть текст Hub → 25 мин → заметки", "F") { create(true) })
            }
            MacroPane.EDIT, MacroPane.REVIEW -> {
                val edit = pane == MacroPane.EDIT
                if (edit) add(Choice(draft.name, "Изменить название") { show(MacroPane.NAME, input = draft.name) })
                for ((i, item) in draft.steps.withIndex()) {
                    add(Choice(item.kind.title, detail(item), "${i + 1}") {
                        step = i
                        show(MacroPane.STEP)
                    })
                }
                if (edit) {
                    if (draft.steps.size < MAX_MACRO_STEPS) add(Choice("Добавить шаг", note = "+") { add() })
                } else add(Choice("Удалить макрос", "Снять его клавиши во всех профилях", "D") { show(MacroPane.DELETE) })
            }
            MacroPane.STEP -> {
                val item = current ?: return@buildList
                if (item.kind != MacroKind.MASK) add(Choice("Изменить", detail(item)) { configure(item.kind, false) })
                add(Choice("Заменить шаг", "Выбрать другое действие") { show(MacroPane.KIND) })
                if (!item.kind.terminal && step > 0) add(Choice("Поднять выше", note = "↑") { reorder(-1) })
                if (draft.steps.getOrNull(step + 1)?.kind?.terminal == false) {
                    add(Choice("Опустить ниже", note = "↓") { reorder(1) })
                }
                add(Choice("Убрать шаг", "Из черновика", "−") {
                    draft = draft.copy(steps = draft.steps.filterIndexed { i, _ -> i != step })
                    show(MacroPane.EDIT, step + 1)
                })
            }
            MacroPane.KIND -> {
                val others = draft.steps.filterIndexed { i, _ -> i != step }
                for (type in MacroKind.entries) {
                    if (type.terminal && others.any { it.kind.terminal }) continue
                    if ((type == MacroKind.PROFILE || type == MacroKind.MASK) && others.any { it.kind == type }) continue
                    val hint = when (type) {
                        MacroKind.PROFILE -> "Ручной выбор · отключит автовыбор"
                        MacroKind.MASK -> "Только скрыть, не раскрывать"
                        MacroKind.TIMER -> "Например, 25м Фокус"
                        MacroKind.REMINDER -> "Через интервал или по часам"
                        MacroKind.NOTE -> "Текст с датой и временем"
                        MacroKind.TASK -> "Название задачи · можно добавить {date} и {time}"
                        else -> "Последний шаг"
                    }
                    add(Choice(type.title, hint) { configure(type, true) })
                }
            }
            MacroPane.PICK -> when (kind) {
                MacroKind.PROFILE -> for (owner in LauncherProfile.entries) {
                    add(Choice(owner.title) { put(MacroStep(kind, owner.name)) })
                }
                MacroKind.OPEN -> for (screen in macroScreens) {
                    add(Choice(screen.title) { put(MacroStep(kind, screen.name)) })
                }
                MacroKind.APP -> for (entry in index().standard(filter, SearchTab.APPS).filterIsInstance<Entry.App>()) {
                    add(Choice(entry.title, entry.app.packageName) { put(MacroStep(kind, entry.app.id)) })
                }
                else -> Unit
            }
            MacroPane.BIND -> for (letter in 'A'..'Z') {
                val key = HoldSlot(letter, shift)
                add(Choice(ui.power.label(ui.holds[key]) ?: "Свободно", note = letter.toString()) { assign(key) })
            }
            else -> Unit
        }
    }
}
