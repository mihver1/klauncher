package dev.klauncher.tasks

import android.content.Context
import android.content.SharedPreferences
import android.util.JsonReader
import android.util.JsonToken
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.StringReader
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray

private const val MAX_TASKS = 500
private const val MAX_QUEUES = 32
private const val TASK = "task:"
private const val QUEUE = "queue:"
private const val PERSONAL = "personal:"
private const val FOCUS = "focus"
private const val MISSING = "Задача не найдена"
private const val NO_FOCUS = "Нет задачи в фокусе"
private const val CLOCK_ERROR = "Проверь время на устройстве"

private val newestFirst = compareByDescending<LocalTask> { it.updatedAt }.thenByDescending { it.createdAt }.thenBy { it.id }
private val byName = compareBy<TaskQueue, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
private val bySlot = compareBy<PersonalTaskState> { it.planned?.order }.thenBy { it.taskId }
private val maxElapsed = Duration.ofMillis(Long.MAX_VALUE)

internal data class TaskFocus(
    val taskId: UUID, val startedAt: Instant, val pausedAt: Instant? = null, val pausedMillis: Long = 0,
) {
    fun elapsedMillis(at: Instant): Long = Duration.between(startedAt, pausedAt ?: at)
        .minusMillis(pausedMillis).coerceIn(Duration.ZERO, maxElapsed).toMillis()
}

private fun String.validText() = none { it >= '\ufffe' } && Charsets.UTF_8.newEncoder().canEncode(this)
private fun String.singleLine() = none { it.isISOControl() || it == '\u2028' || it == '\u2029' } && validText()

internal fun taskTitleError(text: String): String? = when {
    text.trim().length !in 1..512 -> "Название задачи: от 1 до 512 знаков"
    !text.singleLine() -> "Название задачи должно быть одной строкой без управляющих символов"
    else -> null
}

private fun LocalTask.error(): String? = taskTitleError(title) ?: when {
    body.length > 4096 -> "Описание: максимум 4096 знаков"
    !body.validText() -> "Не удалось прочитать описание целиком"
    updatedAt > Instant.MAX.minusMillis(1) -> "Некорректное время изменения задачи"
    else -> null
}

private fun TaskQueue.valid() = id != QueueId.INBOX && name.length <= 60 && name.singleLine()

// Fixed fields and stable domain codes. ISO timestamps keep the full precision of edit revisions.
private fun encode(vararg fields: String): String = JSONArray(fields.toList()).toString()
private fun LocalTask.record() = encode(title, body, queueId.key, status.code, createdAt.toString(), updatedAt.toString())
private fun TaskFocus.record() = encode(taskId.toString(), startedAt.toString(),
    pausedAt?.toString().orEmpty(), pausedMillis.toString())
private fun PersonalTaskState.record() = if (planned == null && nextTurn == null) null else
    encode(planned?.day?.toString().orEmpty(), planned?.order?.toString().orEmpty(), nextTurn?.code.orEmpty())

private inline fun <T> decode(raw: Any?, count: Int, limit: Int = 512, parse: (List<String>) -> T): T? {
    if (raw !is String || raw.length > limit) return null
    return try {
        JsonReader(StringReader(raw)).use { reader ->
            reader.beginArray()
            val fields = List(count) {
                require(reader.peek() == JsonToken.STRING)
                reader.nextString()
            }
            reader.endArray()
            // Reject trailing data and malformed escapes tolerated by JsonReader.
            require(JSONArray(fields).toString() == raw)
            parse(fields)
        }
    } catch (_: Exception) {
        null
    }
}

private fun taskId(key: String) = UUID.fromString(key).also { require(it.toString() == key) }
private fun queueId(key: String) = if (key == QueueId.INBOX.key) QueueId.INBOX else
    QueueId.custom(UUID.fromString(key)).also { require(it.key == key) }

// Closing, deleting or moving a task can leave holes, as can an unreadable personal record on load.
private fun Map<UUID, PersonalTaskState>.compact(): Map<UUID, PersonalTaskState> {
    val result = toMutableMap()
    for ((day, rows) in values.groupBy { it.planned?.day }) {
        if (day == null) continue
        rows.sortedWith(bySlot).forEachIndexed { index, row ->
            if (row.planned?.order != index) result[row.taskId] = row.copy(planned = DaySlot(day, index))
        }
    }
    return result
}

private data class Records(
    val tasks: Map<UUID, LocalTask>,
    val custom: Map<QueueId, TaskQueue>,
    val personal: Map<UUID, PersonalTaskState>,
    val focus: TaskFocus?,
) {
    val items = tasks.values.sortedWith(newestFirst)
    val queues = listOf(TaskQueue.inbox) + custom.values.sortedWith(byName)

    fun recover() = copy(
        personal = personal.mapValues { (id, state) ->
            if (tasks.getValue(id).status == TaskStatus.DONE) state.copy(planned = null) else state
        }.compact(),
        focus = focus?.takeIf { it.taskId in tasks && tasks.getValue(it.taskId).status != TaskStatus.DONE },
    )
}

private fun load(prefs: SharedPreferences): Records {
    val all = prefs.all
    val custom = all.mapNotNull { (key, raw) ->
        if (key?.startsWith(QUEUE) != true) return@mapNotNull null
        decode(raw, 1) { TaskQueue(queueId(key.removePrefix(QUEUE)), it.single()).also { q -> require(q.valid()) } }
    }.sortedBy { it.id.key }.toSortedSet(byName).take(MAX_QUEUES - 1).associateBy { it.id }
    val tasks = all.mapNotNull { (key, raw) ->
        if (key?.startsWith(TASK) != true) return@mapNotNull null
        decode(raw, 6, 32 * 1024) { fields ->
            // A damaged queue record must not hide its tasks or bind them to a namesake.
            val queue = queueId(fields[2]).takeIf { it in custom } ?: QueueId.INBOX
            val task = LocalTask(fields[0], fields[1], queue, TaskStatus.entries.single { it.code == fields[3] },
                taskId(key.removePrefix(TASK)), Instant.parse(fields[4]), Instant.parse(fields[5]))
            require(task.title == fields[0] && task.error() == null)
            task
        }
    }.sortedWith(newestFirst).take(MAX_TASKS).associateBy { it.id }
    val personal = tasks.mapValues { (id, _) ->
        decode(all[PERSONAL + id], 3) { (date, order, turn) ->
            val slot = if (date.isEmpty() && order.isEmpty()) null else
                DaySlot(LocalDate.parse(date), order.toInt().also { require(it < MAX_TASKS) })
            val next = if (turn.isEmpty()) null else NextTurn.entries.single { it.code == turn }
            PersonalTaskState(id, slot, next)
        } ?: PersonalTaskState(id)
    }
    val focus = decode(all[FOCUS], 4) { (key, start, pause, millis) ->
        val value = TaskFocus(taskId(key), Instant.parse(start),
            pause.takeIf { it.isNotEmpty() }?.let(Instant::parse), millis.toLong())
        val span = Duration.between(value.startedAt, value.pausedAt ?: Instant.MAX)
        require(value.pausedMillis >= 0 && span >= Duration.ofMillis(value.pausedMillis))
        value
    }
    return Records(tasks, custom, personal, focus)
}

private inline fun <K, V> SharedPreferences.Editor.writeChanges(
    before: Map<K, V>, after: Map<K, V>, key: (K) -> String, record: (V) -> String?,
) {
    if (before === after) return
    for (id in before.keys) if (id !in after) remove(key(id))
    for ((id, value) in after) if (before[id] != value) putString(key(id), record(value))
}

/** A single UI writer. One private, backup-excluded preference per record; one edit and snapshot per mutation. */
internal class TaskStore(context: Context) {
    private val prefs = context.getSharedPreferences("local_tasks", Context.MODE_PRIVATE)
    // Reads never rewrite preferences. Include recovered slot numbers in the first real edit so
    // a newly appended task cannot jump ahead of an older one on the next restart.
    private var stored = load(prefs)
    private var data by mutableStateOf(stored.recover())
    val items: List<LocalTask> get() = data.items
    val queues: List<TaskQueue> get() = data.queues
    val focus: TaskFocus? get() = data.focus
    fun state(id: UUID): PersonalTaskState = data.personal[id] ?: PersonalTaskState(id)
    fun today(day: LocalDate): List<LocalTask> = data.personal.values.filter { it.planned?.day == day }
        .sortedWith(bySlot).map { data.tasks.getValue(it.taskId) }
    fun hasRoom(count: Int): Boolean = count in 0..(MAX_TASKS - items.size)

    private fun update(next: Records): String? {
        if (next == data) return null
        prefs.edit {
            writeChanges(stored.tasks, next.tasks, { TASK + it }, LocalTask::record)
            writeChanges(stored.custom, next.custom, { QUEUE + it.key }, { encode(it.name) })
            writeChanges(stored.personal, next.personal, { PERSONAL + it }, PersonalTaskState::record)
            if (next.focus != stored.focus) putString(FOCUS, next.focus?.record())
        }
        stored = next
        data = next
        return null
    }

    fun save(task: LocalTask): String? {
        task.error()?.let { return it }
        if (task.queueId != QueueId.INBOX && task.queueId !in data.custom) return "Очередь не найдена"
        val old = data.tasks[task.id]
        if (old == null && !hasRoom(1)) return "Уже $MAX_TASKS задач. Сначала удали ненужную"
        if (old != null && (old.createdAt != task.createdAt || old.updatedAt >= task.updatedAt))
            return "Задача уже изменилась. Открой её заново"
        val done = task.status == TaskStatus.DONE
        return update(data.copy(
            tasks = data.tasks + (task.id to task),
            personal = if (done) planned(task.id, null) else data.personal,
            focus = focus?.takeUnless { done && it.taskId == task.id },
        ))
    }

    fun saveQueue(queue: TaskQueue): String? {
        if (!queue.valid()) return "Нужно название очереди в одну строку до 60 знаков, кроме Inbox"
        if (queues.any { it.id != queue.id && it.name.equals(queue.name, ignoreCase = true) })
            return "Очередь с таким названием уже есть"
        if (queue.id !in data.custom && queues.size >= MAX_QUEUES) return "Уже $MAX_QUEUES очереди"
        return update(data.copy(custom = data.custom + (queue.id to queue)))
    }

    fun remove(id: UUID): String? {
        if (id !in data.tasks) return MISSING
        return update(data.copy(tasks = data.tasks - id, personal = (data.personal - id).compact(),
            focus = focus?.takeUnless { it.taskId == id }))
    }

    fun removeQueue(id: QueueId): String? {
        if (id == QueueId.INBOX) return "Inbox нельзя удалить"
        if (id !in data.custom) return "Очередь не найдена"
        if (items.any { it.queueId == id }) return "Сначала перенеси задачи из очереди"
        return update(data.copy(custom = data.custom - id))
    }

    fun turn(id: UUID, value: NextTurn?): String? {
        if (id !in data.tasks) return MISSING
        return update(data.copy(personal = data.personal + (id to state(id).copy(nextTurn = value))))
    }

    private fun openError(id: UUID): String? = when (data.tasks[id]?.status) {
        null -> MISSING
        TaskStatus.DONE -> "Сначала открой задачу заново"
        else -> null
    }

    private fun planned(id: UUID, day: LocalDate?): Map<UUID, PersonalTaskState> {
        val old = state(id)
        if (old.planned?.day == day) return data.personal
        val slot = day?.let { DaySlot(it, today(it).size) }
        return (data.personal + (id to old.copy(planned = slot))).compact()
    }

    fun plan(id: UUID, day: LocalDate?): String? {
        openError(id)?.let { return it }
        return update(data.copy(personal = planned(id, day)))
    }

    fun reorder(id: UUID, delta: Int): String? {
        val slot = state(id).planned ?: return "Задачи нет в плане дня"
        val rows = today(slot.day).toMutableList()
        if (delta == 0 || delta !in -slot.order..(rows.lastIndex - slot.order)) return "Нельзя переместить задачу дальше"
        rows.add(slot.order + delta, rows.removeAt(slot.order))
        val personal = data.personal.toMutableMap()
        rows.forEachIndexed { index, task -> personal[task.id] = state(task.id).copy(planned = DaySlot(slot.day, index)) }
        return update(data.copy(personal = personal))
    }

    fun startFocus(id: UUID, day: LocalDate, at: Instant): String? {
        openError(id)?.let { return it }
        return update(data.copy(personal = planned(id, day), focus = TaskFocus(id, at)))
    }

    fun pauseFocus(at: Instant): String? {
        val old = focus ?: return NO_FOCUS
        val next = if (old.pausedAt == null) {
            if (Duration.between(old.startedAt, at) < Duration.ofMillis(old.pausedMillis)) return CLOCK_ERROR
            old.copy(pausedAt = at)
        } else {
            val total = Duration.between(old.pausedAt, at).plusMillis(old.pausedMillis)
            if (at < old.pausedAt || total > maxElapsed) return CLOCK_ERROR
            old.copy(pausedAt = null, pausedMillis = total.toMillis())
        }
        return update(data.copy(focus = next))
    }

    fun stopFocus(): String? {
        if (focus == null) return NO_FOCUS
        return update(data.copy(focus = null))
    }
}
