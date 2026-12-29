package dev.klauncher.tasks

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LocalTaskTest {
    private val now = Instant.parse("2026-12-29T13:00:00Z")

    @Test fun captureStartsInInboxWithoutDerivingIdentityFromText() {
        val task = LocalTask("  Купить хлеб  ", body = "  детали\n", createdAt = now)
        assertEquals("Купить хлеб", task.title)
        assertEquals("  детали\n", task.body)
        assertEquals(TaskQueue.inbox.id, task.queueId)
        assertEquals("inbox", task.queueId.key)
        assertEquals(TaskStatus.BACKLOG, task.status)
        assertEquals(now, task.updatedAt)
        assertNotEquals(task.id, LocalTask(task.title, body = task.body, createdAt = now).id)
        assertThrows(IllegalArgumentException::class.java) { LocalTask(" \t ") }
        assertThrows(IllegalArgumentException::class.java) { task.edit(title = "  ") }
    }

    @Test fun queueNamesCanChangeButInboxIsReserved() {
        val uuid = UUID.fromString("ab7ed602-7004-4d23-87f4-335988124abc")
        val queue = TaskQueue(QueueId.custom(uuid), "Работа")
        assertEquals("AB7ED602-7004-4D23-87F4-335988124ABC", queue.id.key)
        assertEquals(queue.id, queue.copy(name = "Проекты").id)
        assertThrows(IllegalArgumentException::class.java) { TaskQueue.inbox.copy(name = "Другое") }
        for (name in listOf("INBOX", "inbox", " Inbox ", " ")) {
            assertThrows(IllegalArgumentException::class.java) { queue.copy(name = name) }
        }
    }

    @Test fun movingAndReopeningPreservePersonalReferencesAndCreationTime() {
        val task = LocalTask("Звонок", createdAt = now)
        val slot = DaySlot(LocalDate.parse("2026-12-29"), 2)
        val plan = PersonalTaskState(task.id, slot, NextTurn.MY_TURN)
        val target = QueueId.custom()
        val working = task.edit(queueId = target, status = TaskStatus.IN_PROGRESS, at = now.plusSeconds(10))
        val waiting = plan.copy(nextTurn = NextTurn.WAITING)
        assertEquals(slot, waiting.planned)
        assertEquals(TaskStatus.IN_PROGRESS, working.status)
        val done = working.edit(status = TaskStatus.DONE, at = now.plusSeconds(20))
        val reopened = done.edit(title = "Перезвонить", status = TaskStatus.READY, at = now.plusSeconds(30))
        assertEquals(waiting.taskId, reopened.id)
        assertEquals(now, reopened.createdAt)
        assertEquals(target, reopened.queueId)
        assertEquals(TaskStatus.READY, reopened.status)
        assertEquals(NextTurn.WAITING, waiting.copy(planned = null).nextTurn)
        assertThrows(IllegalArgumentException::class.java) { slot.copy(order = -1) }
    }

    @Test fun localRevisionsAdvanceEvenIfTheClockGoesBackButNotForNoOps() {
        val task = LocalTask("Задача", createdAt = now)
        assertSame(task, task.edit(title = "  Задача ", at = now.plusSeconds(1)))
        val first = task.edit(body = "Текст", at = now)
        val next = first.edit(status = TaskStatus.READY, at = now.minusSeconds(30))
        assertTrue(first.updatedAt > task.updatedAt)
        assertTrue(next.updatedAt > first.updatedAt)
        assertEquals("Текст", next.body)
        assertThrows(IllegalArgumentException::class.java) {
            LocalTask("Задача", createdAt = now, updatedAt = now.minusSeconds(1))
        }
    }

    @Test fun stableCodesMatchTrackyWithoutUsingDisplayNames() {
        assertEquals("backlog", TaskStatus.BACKLOG.code)
        assertEquals("ready", TaskStatus.READY.code)
        assertEquals("inProgress", TaskStatus.IN_PROGRESS.code)
        assertEquals("done", TaskStatus.DONE.code)
        assertEquals("myTurn", NextTurn.MY_TURN.code)
        assertEquals("waiting", NextTurn.WAITING.code)
    }
}
