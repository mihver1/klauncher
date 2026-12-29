package dev.klauncher

import android.content.Context
import androidx.compose.runtime.*
import dev.klauncher.tasks.*
import java.util.UUID

internal enum class TaskTab(val label: String) {
    ALL("Все"), TODAY("Сегодня"), QUEUES("Очереди"), DONE("Готово"), FOCUS("Фокус"),
}

internal val TaskStatus.label get() = when (this) {
    TaskStatus.BACKLOG -> "Бэклог"
    TaskStatus.READY -> "К работе"
    TaskStatus.IN_PROGRESS -> "В работе"
    TaskStatus.DONE -> "Готово"
}

private val NextTurn?.label get() = when (this) {
    NextTurn.MY_TURN -> "Мой ход"
    NextTurn.WAITING -> "Жду"
    null -> "Не задан"
}

internal enum class TaskPane(val title: String) {
    LIST("Задачи"), CARD("Задача"), STATUS("Статус"), TURN("Чей ход?"), MOVE("В очередь"),
    CREATE("Новая задача"), TITLE("Название"), BODY("Описание"),
    NEW_QUEUE("Новая очередь"), RENAME("Имя очереди"),
    DELETE("Удалить?"), DELETE_QUEUE("Удалить?"), REPLACE("Сменить фокус?"),
}

/** The same choices drive taps and key presses. Only IDs, not editable copies, survive navigation. */
internal class TaskPanel(context: Context, private val ui: Launcher) {
    val store by lazy { TaskStore(context.applicationContext) }
    var tab by mutableStateOf(TaskTab.ALL); private set
    var pane by mutableStateOf(TaskPane.LIST); private set
    private var folder by mutableStateOf<QueueId?>(null)
    private var id by mutableStateOf<UUID?>(null)
    private var turnFilter by mutableStateOf<NextTurn?>(null)
    private var position by mutableIntStateOf(0)
    private var listPosition = 0
    var text by mutableStateOf(""); private set
    var problem by mutableStateOf(""); private set
    val editing get() = when (pane) {
        TaskPane.CREATE, TaskPane.TITLE, TaskPane.BODY, TaskPane.NEW_QUEUE, TaskPane.RENAME -> true
        else -> false
    }
    val multiline get() = pane == TaskPane.BODY
    val directory get() = tab == TaskTab.QUEUES && folder == null
    val queue get() = store.queues.find { it.id == folder }
    val current get() = store.items.find { it.id == id }
    val focused get() = tab == TaskTab.FOCUS && store.focus != null
    val filterLabel get() = turnFilter?.label ?: "Все открытые"
    private val day by derivedStateOf { ui.now.toLocalDate() }
    private val visible by derivedStateOf {
        when (tab) {
            TaskTab.ALL -> store.items.filter { it.status != TaskStatus.DONE &&
                (turnFilter == null || store.state(it.id).nextTurn == turnFilter) }
            TaskTab.QUEUES -> store.items.filter { it.queueId == folder }
            TaskTab.TODAY -> store.today(day)
            TaskTab.DONE -> store.items.filter { it.status == TaskStatus.DONE }
            TaskTab.FOCUS -> store.items.filter { it.status != TaskStatus.DONE &&
                (store.focus == null || it.id == store.focus?.taskId) }
        }
    }
    val rows by derivedStateOf { choices() }
    val cursor get() = position.coerceIn(0, rows.lastIndex.coerceAtLeast(0))

    fun close() {
        folder = null
        id = null
        turnFilter = null
        tab = TaskTab.ALL
        show(TaskPane.LIST)
    }

    fun open(target: TaskTab, task: UUID? = null) {
        close()
        tab = target
        if (task != null) {
            val item = store.items.find { it.id == task } ?: return fail("Задача недоступна")
            if (item.status == TaskStatus.DONE) tab = TaskTab.DONE
            card(item)
        }
    }

    fun capture(title: String) {
        if (ui.page != Page.SEARCH) return
        taskTitleError(title)?.let { return ui.message(it) }
        store.save(LocalTask(title, createdAt = ui.dayClock().toInstant()))?.let { return ui.message(it) }
        ui.home()
        ui.message("Задача добавлена в Inbox")
    }

    private fun fail(reason: String) { problem = reason }

    private fun show(target: TaskPane, index: Int = 0, initial: String = "") {
        pane = target
        position = index.coerceAtLeast(0)
        text = initial
        problem = ""
    }

    private fun card(task: LocalTask) {
        id = task.id
        listPosition = visible.indexOfFirst { it.id == task.id }.takeIf { it >= 0 } ?: position
        show(TaskPane.CARD)
    }

    private fun list() {
        val index = visible.indexOfFirst { it.id == id }
        id = null
        show(TaskPane.LIST, if (index < 0) listPosition else index)
    }

    fun tab(delta: Int) {
        if (ui.page != Page.TASKS || pane != TaskPane.LIST) return
        open(TaskTab.entries[(tab.ordinal + delta).mod(TaskTab.entries.size)])
    }

    fun move(delta: Int): Boolean {
        if (ui.page != Page.TASKS || editing) return false
        position = (cursor + delta).mod(rows.size.coerceAtLeast(1))
        problem = ""
        return true
    }

    fun back() {
        if (ui.page != Page.TASKS) return
        when (pane) {
            TaskPane.LIST -> if (folder != null) {
                val index = store.queues.indexOfFirst { it.id == folder }
                folder = null
                show(TaskPane.LIST, index)
            } else if (!ui.backToSearch()) ui.home()
            TaskPane.CARD -> if (!ui.backToSearch()) list()
            TaskPane.CREATE, TaskPane.NEW_QUEUE, TaskPane.RENAME, TaskPane.DELETE_QUEUE -> show(TaskPane.LIST, listPosition)
            else -> show(TaskPane.CARD)
        }
    }

    fun change(value: String) {
        if (ui.page != Page.TASKS || !editing) return
        text = value
        problem = ""
    }

    fun enter() {
        if (ui.page != Page.TASKS) return
        if (editing) saveInput() else rows.getOrNull(cursor)?.activate?.invoke()
    }

    fun pick(page: TaskPane, index: Int, choice: Choice) {
        if (ui.page != Page.TASKS || pane != page || rows.getOrNull(index) !== choice) return
        position = index
        choice.activate()
    }

    private fun saveInput() {
        val name = text.trim()
        when (pane) {
            TaskPane.NEW_QUEUE, TaskPane.RENAME -> {
                if (name.isEmpty() || name.equals("Inbox", true)) return fail("Введи имя, отличное от Inbox")
                val queueId = if (pane == TaskPane.RENAME) folder ?: return else QueueId.custom()
                store.saveQueue(TaskQueue(queueId, name))?.let { return fail(it) }
                folder = queueId
                show(TaskPane.LIST)
            }
            TaskPane.BODY -> current?.let { revise(it, it.edit(body = text, at = ui.dayClock().toInstant())) }
            TaskPane.TITLE, TaskPane.CREATE -> {
                taskTitleError(name)?.let { return fail(it) }
                val now = ui.dayClock()
                if (pane == TaskPane.TITLE) {
                    val task = current ?: return fail("Задача недоступна")
                    return revise(task, task.edit(title = name, at = now.toInstant()))
                }
                val task = LocalTask(name, queueId = folder ?: QueueId.INBOX, createdAt = now.toInstant())
                store.save(task)?.let { return fail(it) }
                turnFilter = null
                card(task)
                if (tab == TaskTab.TODAY) store.plan(task.id, now.toLocalDate())?.let { fail(it) }
            }
            else -> Unit
        }
    }

    private fun revise(before: LocalTask, after: LocalTask) {
        if (after !== before) store.save(after)?.let { return fail(it) }
        show(TaskPane.CARD)
    }

    private fun toggleDone(task: LocalTask) {
        val status = if (task.status == TaskStatus.DONE) TaskStatus.BACKLOG else TaskStatus.DONE
        store.save(task.edit(status = status, at = ui.dayClock().toInstant()))?.let { return fail(it) }
        if (pane == TaskPane.CARD) {
            if (!ui.backToSearch()) list()
        } else position = visible.indexOfFirst { it.id == task.id }.takeIf { it >= 0 } ?: position
    }

    private fun togglePlan(task: LocalTask) {
        val today = ui.dayClock().toLocalDate()
        val planned = store.state(task.id).planned?.day == today
        problem = store.plan(task.id, if (planned) null else today).orEmpty()
    }

    private fun focus(task: LocalTask, replace: Boolean = false) {
        val active = store.focus
        if (active?.taskId != task.id) {
            if (active != null && !replace) {
                if (pane != TaskPane.CARD) card(task)
                return show(TaskPane.REPLACE)
            }
            val now = ui.dayClock()
            store.startFocus(task.id, now.toLocalDate(), now.toInstant())?.let { return fail(it) }
        }
        open(TaskTab.FOCUS)
    }

    private fun reorder(delta: Int) {
        val task = visible.getOrNull(cursor) ?: return
        if (cursor + delta !in visible.indices) return
        if (day != ui.dayClock().toLocalDate()) return fail("День сменился · обнови план")
        store.reorder(task.id, delta)?.let { return fail(it) }
        position = visible.indexOfFirst { it.id == task.id }
        problem = ""
    }

    fun key(key: Char): Boolean {
        if (ui.page != Page.TASKS || editing) return false
        when (key) {
            'J' -> return move(1)
            'K' -> return move(-1)
            ' ' -> { enter(); return true }
        }
        if (pane != TaskPane.LIST) {
            val index = rows.indexOfFirst { it.note == key.toString() }
            if (index < 0) return false
            pick(pane, index, rows[index])
            return true
        }
        val task = if (focused) visible.firstOrNull() else visible.getOrNull(cursor)
        val custom = folder != null && folder != QueueId.INBOX
        when {
            key == 'N' -> {
                listPosition = cursor
                show(if (directory) TaskPane.NEW_QUEUE else TaskPane.CREATE)
            }
            custom && key == 'R' -> {
                listPosition = cursor
                show(TaskPane.RENAME, initial = queue?.name.orEmpty())
            }
            custom && key == 'X' -> {
                if (visible.isNotEmpty()) fail("Сначала перенеси задачи из очереди") else {
                    listPosition = cursor
                    show(TaskPane.DELETE_QUEUE)
                }
            }
            key == 'W' && tab == TaskTab.ALL -> {
                turnFilter = when (turnFilter) {
                    null -> NextTurn.MY_TURN
                    NextTurn.MY_TURN -> NextTurn.WAITING
                    NextTurn.WAITING -> null
                }
                show(TaskPane.LIST)
            }
            tab == TaskTab.TODAY && key == 'U' -> reorder(-1)
            tab == TaskTab.TODAY && key == 'I' -> reorder(1)
            focused && key == 'P' -> problem = store.pauseFocus(ui.dayClock().toInstant()).orEmpty()
            focused && key == 'S' -> {
                problem = store.stopFocus().orEmpty()
                position = 0
            }
            task == null -> return false
            key == 'D' -> toggleDone(task)
            key == 'T' -> togglePlan(task)
            key == 'F' && task.status != TaskStatus.DONE -> focus(task)
            else -> return false
        }
        return true
    }

    private fun summary(task: LocalTask): String {
        val state = store.state(task.id)
        return listOfNotNull(task.status.label, state.nextTurn?.label,
            if (store.focus?.taskId == task.id) "Фокус" else if (state.planned?.day == day && tab != TaskTab.TODAY) "Сегодня" else null,
            store.queues.find { it.id == task.queueId }?.name.takeIf { folder == null },
        ).joinToString(" · ")
    }

    private fun listRows(): List<Choice> = buildList {
        if (directory) {
            val counts = store.items.groupingBy { it.queueId }.eachCount()
            store.queues.forEach { queue ->
                add(Choice(queue.name, "Задач: ${counts[queue.id] ?: 0}") {
                    folder = queue.id
                    show(TaskPane.LIST)
                })
            }
            return@buildList
        }
        visible.forEachIndexed { index, task ->
            val number = if (tab == TaskTab.TODAY) "${index + 1}" else ""
            add(Choice(task.title, summary(task), number) {
                if (tab == TaskTab.FOCUS && !focused) focus(task) else card(task)
            })
        }
        if (focused) {
            val timer = store.focus ?: return@buildList
            val elapsed = timer.elapsedMillis(ui.now.toInstant()) / 60_000
            val pause = timer.pausedAt != null
            add(Choice(if (pause) "Продолжить" else "Пауза",
                (if (pause) "На паузе" else "В фокусе") + " · $elapsed мин", "P") { key('P') })
            add(Choice("Завершить фокус", "Задача останется открытой", "S") { key('S') })
            add(Choice("Задача выполнена", "Убрать из плана и завершить фокус", "D") { key('D') })
        }
    }

    private fun choices(): List<Choice> {
        if (pane == TaskPane.LIST) return listRows()
        if (editing) return emptyList()
        if (pane == TaskPane.DELETE_QUEUE || pane == TaskPane.DELETE || pane == TaskPane.REPLACE) {
            val replace = pane == TaskPane.REPLACE
            val name = if (pane == TaskPane.DELETE_QUEUE) queue?.name else current?.title
            return listOf(Choice("Отмена", note = "Esc", activate = ::back),
                Choice(if (replace) "Начать новый фокус" else "Удалить навсегда", name.orEmpty(), "Y") {
                    when (pane) {
                        TaskPane.DELETE_QUEUE -> folder?.let {
                            store.removeQueue(it)?.let { error -> return@Choice fail(error) }
                            open(TaskTab.QUEUES)
                        }
                        TaskPane.DELETE -> id?.let {
                            store.remove(it)?.let { error -> return@Choice fail(error) }
                            if (!ui.backToSearch()) list()
                        }
                        TaskPane.REPLACE -> current?.let { focus(it, replace = true) }
                        else -> Unit
                    }
                })
        }
        val task = current ?: return emptyList()
        val state = store.state(task.id)
        return when (pane) {
            TaskPane.STATUS -> TaskStatus.entries.map { status ->
                Choice(status.label, if (status == task.status) "Текущий статус" else "") {
                    revise(task, task.edit(status = status, at = ui.dayClock().toInstant()))
                }
            }
            TaskPane.TURN -> (NextTurn.entries + null).map { turn ->
                Choice(turn.label, if (turn == state.nextTurn) "Выбрано" else "") {
                    store.turn(task.id, turn)?.let { return@Choice fail(it) }
                    show(TaskPane.CARD)
                }
            }
            TaskPane.MOVE -> store.queues.map { queue ->
                Choice(queue.name, if (task.queueId == queue.id) "Текущая очередь" else "") {
                    revise(task, task.edit(queueId = queue.id, at = ui.dayClock().toInstant()))
                }
            }
            TaskPane.CARD -> buildList {
                add(Choice(task.title, summary(task), "E") { show(TaskPane.TITLE, initial = task.title) })
                add(Choice("Описание", task.body.ifBlank { "Добавить текст" }, "B") {
                    show(TaskPane.BODY, initial = task.body)
                })
                add(Choice("Статус", task.status.label, "S") { show(TaskPane.STATUS, task.status.ordinal) })
                add(Choice("Чей ход?", state.nextTurn.label, "W") {
                    show(TaskPane.TURN, state.nextTurn?.ordinal ?: NextTurn.entries.size)
                })
                if (task.status != TaskStatus.DONE) {
                    val today = state.planned?.day == day
                    add(Choice(if (today) "Убрать из плана" else "На сегодня", note = "T") { togglePlan(task) })
                    val active = store.focus?.taskId == task.id
                    add(Choice(if (active) "Открыть фокус" else "В фокус",
                        if (active) "Перейти к текущему сеансу" else "Добавить в план без смены статуса", "F") { focus(task) })
                }
                val index = store.queues.indexOfFirst { it.id == task.queueId }
                add(Choice("Очередь", store.queues[index].name, "Q") { show(TaskPane.MOVE, index) })
                add(Choice(if (task.status == TaskStatus.DONE) "Вернуть в бэклог" else "Выполнено", note = "D") {
                    toggleDone(task)
                })
                add(Choice("Удалить задачу", note = "X") { show(TaskPane.DELETE) })
            }
            else -> emptyList()
        }
    }
}
