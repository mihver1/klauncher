package dev.klauncher.tasks

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The built-in queue is shared by convention; a custom queue is never identified by its name. */
@JvmInline
internal value class QueueId private constructor(val key: String) {
    companion object {
        val INBOX = QueueId("inbox")
        fun custom(id: UUID = UUID.randomUUID()) = QueueId(id.toString().uppercase())
    }
}

internal data class TaskQueue(val id: QueueId, val name: String) {
    init {
        require(name.isNotBlank() && name == name.trim())
        require(if (id == QueueId.INBOX) name == "Inbox" else !name.equals("Inbox", ignoreCase = true))
    }

    companion object {
        val inbox = TaskQueue(QueueId.INBOX, "Inbox")
    }
}

// Stable domain codes, independent of UI translations, enum names and declaration order.
internal enum class TaskStatus(val code: String) {
    BACKLOG("backlog"), READY("ready"), IN_PROGRESS("inProgress"), DONE("done"),
}

/** Only the UUID identifies a task. Moving, editing or reopening it must preserve all references. */
internal class LocalTask(
    title: String,
    val body: String = "",
    val queueId: QueueId = QueueId.INBOX,
    val status: TaskStatus = TaskStatus.BACKLOG,
    val id: UUID = UUID.randomUUID(),
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = createdAt,
) {
    val title = title.trim()

    init {
        require(this.title.isNotEmpty())
        require(updatedAt >= createdAt)
    }

    fun edit(
        title: String = this.title,
        body: String = this.body,
        queueId: QueueId = this.queueId,
        status: TaskStatus = this.status,
        at: Instant = Instant.now(),
    ): LocalTask {
        val clean = title.trim()
        if (clean == this.title && body == this.body && queueId == this.queueId && status == this.status) return this
        // A local revision marker, not a way to order concurrent edits on different devices.
        return LocalTask(clean, body, queueId, status, id, createdAt, maxOf(at, updatedAt.plusMillis(1)))
    }
}

internal enum class NextTurn(val code: String) { MY_TURN("myTurn"), WAITING("waiting") }

/** A slot in a local calendar day is neither a deadline nor a workflow status. */
internal data class DaySlot(val day: LocalDate, val order: Int) {
    init { require(order >= 0) }
}

internal data class PersonalTaskState(
    val taskId: UUID,
    val planned: DaySlot? = null,
    val nextTurn: NextTurn? = null,
)
