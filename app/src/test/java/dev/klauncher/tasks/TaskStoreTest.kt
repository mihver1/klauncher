package dev.klauncher.tasks

import android.content.Context
import androidx.core.content.edit
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("local_tasks", Context.MODE_PRIVATE)
    private val now = Instant.parse("2026-12-29T23:59:59.123456789Z")
    private val day = LocalDate.parse("2026-12-29")
    private val tomorrow = day.plusDays(1)

    private fun TaskStore.assertDay(date: LocalDate, vararg tasks: LocalTask) {
        assertEquals(tasks.map { it.id }, today(date).map { it.id })
        tasks.forEachIndexed { i, task -> assertEquals(DaySlot(date, i), state(task.id).planned) }
    }

    @Test fun equalTitlesAreIndependentAndRevisionsQueueMovesAndRenamesKeepReferences() {
        val store = TaskStore(app)
        val queue = TaskQueue(QueueId.custom(), "Работа")
        val first = LocalTask("  Купить хлеб  ", "  & <текст> 📝\r\n\t\"чай\"  ", createdAt = now)
        val second = LocalTask(first.title, createdAt = now.plusNanos(1))
        assertNull(store.saveQueue(queue))
        assertNull(store.save(first))
        assertNull(store.save(second))
        assertEquals(listOf(second.id, first.id), store.items.map { it.id })
        assertNull(store.turn(first.id, NextTurn.WAITING))
        assertNull(store.plan(first.id, day))
        val moved = first.edit(title = "  Купить батон  ", status = TaskStatus.IN_PROGRESS, queueId = queue.id, at = now)
        assertNull(store.save(moved))
        val renamed = queue.copy(name = "Личное")
        assertNull(store.saveQueue(renamed))
        assertNotNull(store.removeQueue(queue.id))
        val restored = TaskStore(app)
        assertEquals(listOf(TaskQueue.inbox, renamed), restored.queues)
        assertEquals(listOf(first.id, second.id), restored.items.map { it.id })
        val task = restored.items.first()
        assertEquals("Купить батон", task.title)
        assertEquals(first.body, task.body)
        assertEquals(first.createdAt, task.createdAt)
        assertEquals(moved.updatedAt, task.updatedAt)
        assertEquals(queue.id, task.queueId)
        assertEquals(TaskStatus.IN_PROGRESS, task.status)
        assertEquals(PersonalTaskState(first.id, DaySlot(day, 0), NextTurn.WAITING), restored.state(first.id))
        assertEquals(PersonalTaskState(second.id), restored.state(second.id))
    }

    @Test fun invalidOrStaleEditsNeverReplaceGoodTextOrChangeItsRevision() {
        val store = TaskStore(app)
        val first = LocalTask("Я".repeat(512), "ю".repeat(4096), createdAt = now)
        assertNull(taskTitleError("  ${first.title}  "))
        assertNotNull(taskTitleError("  "))
        assertNull(store.save(first))
        val latest = first.edit(status = TaskStatus.READY, at = now.plusSeconds(5))
        assertNull(store.save(latest))
        val before = prefs.all
        assertNotNull(store.save(latest))
        assertNotNull(store.save(first.edit(title = "Старое", at = now.plusSeconds(4))))
        assertNotNull(store.save(LocalTask("Другой", id = first.id, createdAt = now.plusSeconds(6))))
        assertNotNull(store.save(latest.edit(queueId = QueueId.custom())))
        for (bad in listOf(first.title + "!", "а\nб", "а\tб", "а\u0085б", "а\u2028б", "а\u2029б", "а\ud800", "\udfffб")) {
            assertNotNull(taskTitleError(bad))
            assertNotNull(store.save(latest.edit(title = bad)))
        }
        for (bad in listOf(first.body + "!", "текст\ud800")) assertNotNull(store.save(latest.edit(body = bad)))
        assertEquals(before, prefs.all)
        val saved = TaskStore(app).items.single()
        assertEquals(first.title, saved.title)
        assertEquals(first.body, saved.body)
        assertEquals(latest.updatedAt, saved.updatedAt)
    }

    @Test fun inboxIsPermanentAndCustomQueuesAreUniqueBoundedAndRemovableOnlyWhenEmpty() {
        val store = TaskStore(app)
        val queue = TaskQueue(QueueId.custom(), "Я".repeat(60))
        assertNotNull(store.saveQueue(TaskQueue.inbox))
        assertNotNull(store.removeQueue(QueueId.INBOX))
        assertNull(store.saveQueue(queue))
        assertNotNull(store.saveQueue(TaskQueue(QueueId.custom(), queue.name.lowercase())))
        for (bad in listOf(queue.name + "я", "а\nб", "а\u2029б", "а\ud800"))
            assertNotNull(store.saveQueue(queue.copy(name = bad)))
        repeat(30) { assertNull(store.saveQueue(TaskQueue(QueueId.custom(), "Проект $it"))) }
        assertNotNull(store.saveQueue(queue.copy(name = "ПРОЕКТ 0")))
        assertNotNull(store.saveQueue(TaskQueue(QueueId.custom(), "Лишняя")))
        assertNull(store.saveQueue(queue.copy(name = "Архив")))
        val task = LocalTask("Готово", queueId = queue.id, status = TaskStatus.DONE)
        assertNull(store.save(task))
        val restored = TaskStore(app)
        assertEquals(32, restored.queues.size)
        assertEquals(TaskQueue.inbox, restored.queues.first())
        assertNotNull(restored.removeQueue(queue.id))
        assertNull(restored.remove(task.id))
        assertNull(restored.removeQueue(queue.id))
        assertNotNull(restored.removeQueue(queue.id))
        assertTrue(TaskStore(app).queues.none { it.id == queue.id })
    }

    @Test fun fullStoreRejectsOverflowWithoutEvictionButAllowsEditingAndReusingFreedSpace() {
        val first = LocalTask("Задача", createdAt = now)
        assertNull(TaskStore(app).save(first))
        val record = prefs.getString("task:${first.id}", null)!!
        prefs.edit { repeat(498) { putString("task:${UUID.randomUUID()}", record) } }
        val store = TaskStore(app)
        assertFalse(store.hasRoom(-1))
        assertFalse(store.hasRoom(Int.MAX_VALUE))
        assertFalse(store.hasRoom(2))
        assertTrue(store.hasRoom(1))
        val last = LocalTask("Последняя")
        assertNull(store.save(last))
        assertTrue(store.hasRoom(0))
        assertFalse(store.hasRoom(1))
        val extra = LocalTask("Лишняя")
        assertNotNull(store.save(extra))
        assertNull(store.save(first.edit(title = "Изменено")))
        val restored = TaskStore(app)
        assertEquals(500, restored.items.size)
        assertEquals("Изменено", restored.items.single { it.id == first.id }.title)
        assertTrue(restored.items.none { it.id == extra.id })
        assertNull(restored.remove(last.id))
        assertNull(restored.save(extra))
    }

    @Test fun movingBetweenDaysReorderingAndRemovingAlwaysKeepContiguousIndependentSlots() {
        val store = TaskStore(app)
        val (a, b, c, d, e) = List(5) { LocalTask("Задача $it") }
        for (task in listOf(a, b, c, d, e)) {
            assertNull(store.save(task))
            assertNull(store.plan(task.id, if (task == e) tomorrow else day))
        }
        assertNull(store.plan(b.id, day))
        assertNotNull(store.reorder(a.id, -1))
        assertNotNull(store.reorder(b.id, Int.MAX_VALUE))
        assertNotNull(store.reorder(d.id, 1))
        store.assertDay(day, a, b, c, d)
        assertNull(store.reorder(c.id, -2))
        assertNull(store.reorder(a.id, 1))
        store.assertDay(day, c, b, a, d)
        assertNull(store.turn(b.id, NextTurn.MY_TURN))
        assertNull(store.plan(b.id, tomorrow))
        assertNull(store.plan(c.id, null))
        assertNotNull(store.reorder(c.id, 1))
        assertNull(store.remove(a.id))
        val restored = TaskStore(app)
        restored.assertDay(day, d)
        restored.assertDay(tomorrow, e, b)
        restored.assertDay(tomorrow.plusDays(1))
        assertEquals(NextTurn.MY_TURN, restored.state(b.id).nextTurn)
        assertEquals(setOf(b.id, c.id, d.id, e.id), restored.items.map { it.id }.toSet())
        assertNull(restored.turn(b.id, null))
        assertNull(TaskStore(app).state(b.id).nextTurn)
    }

    @Test fun pauseResumeReplacementAndStopPersistAcrossMidnightWithoutChangingWorkflow() {
        var store = TaskStore(app)
        val a = LocalTask("Готова", status = TaskStatus.READY, createdAt = now)
        val b = LocalTask("Другая", createdAt = now)
        assertNull(store.save(a))
        assertNull(store.save(b))
        assertNull(store.startFocus(a.id, day, now))
        store = TaskStore(app)
        assertEquals(TaskFocus(a.id, now), store.focus)
        assertEquals(0L, store.focus!!.elapsedMillis(now.minusSeconds(5)))
        assertNotNull(store.pauseFocus(now.minusSeconds(1)))
        assertNull(store.pauseFocus(now.plusSeconds(2)))
        store = TaskStore(app)
        assertEquals(2000L, store.focus!!.elapsedMillis(now.plusSeconds(300)))
        assertNotNull(store.pauseFocus(now.plusSeconds(1)))
        assertNull(store.pauseFocus(now.plusSeconds(12)))
        assertNull(store.pauseFocus(now.plusSeconds(15)))
        assertNull(store.pauseFocus(now.plusSeconds(18)))
        store = TaskStore(app)
        assertEquals(TaskFocus(a.id, now, pausedMillis = 13000), store.focus)
        assertEquals(12000L, store.focus!!.elapsedMillis(now.plusSeconds(25)))
        assertEquals(TaskStatus.READY, store.today(day).single().status)
        store.assertDay(tomorrow)
        assertNull(store.startFocus(b.id, tomorrow, now.plusSeconds(30)))
        assertEquals(b.id, TaskStore(app).focus!!.taskId)
        assertNull(store.stopFocus())
        store = TaskStore(app)
        assertNull(store.focus)
        store.assertDay(day, a)
        store.assertDay(tomorrow, b)
        assertNotNull(store.pauseFocus(now))
    }

    @Test fun doneKeepsTurnButClearsSlotAndFocusAndRemovalClearsEveryReference() {
        var store = TaskStore(app)
        val a = LocalTask("Первая", createdAt = now)
        val b = LocalTask("Следующая", createdAt = now)
        assertNull(store.save(a))
        assertNull(store.save(b))
        assertNull(store.turn(a.id, NextTurn.WAITING))
        assertNull(store.startFocus(a.id, day, now))
        assertNull(store.plan(b.id, day))
        val done = a.edit(status = TaskStatus.DONE, at = now)
        assertNull(store.save(done))
        store = TaskStore(app)
        assertEquals(TaskStatus.DONE, store.items.first().status)
        assertNull(store.focus)
        store.assertDay(day, b)
        assertEquals(PersonalTaskState(a.id, nextTurn = NextTurn.WAITING), store.state(a.id))
        assertNotNull(store.plan(a.id, day))
        assertNotNull(store.startFocus(a.id, day, now))
        assertNull(store.save(done.edit(status = TaskStatus.READY, at = now)))
        store.assertDay(day, b)
        assertNull(store.startFocus(a.id, day, now))
        assertNull(store.reorder(a.id, -1))
        assertNull(store.remove(a.id))
        store = TaskStore(app)
        assertNull(store.focus)
        store.assertDay(day, b)
        assertEquals(PersonalTaskState(a.id), store.state(a.id))
        assertFalse(prefs.contains("personal:${a.id}"))
        assertNotNull(store.remove(a.id))
        assertNotNull(store.turn(a.id, NextTurn.MY_TURN))
        assertNotNull(store.plan(a.id, day))
        assertNotNull(store.startFocus(a.id, day, now))
    }

    @Test fun malformedRecordsAreIsolatedAndCannotHideTasksOrLeaveDanglingFocusAndOrderGaps() {
        val store = TaskStore(app)
        val queue = TaskQueue(QueueId.custom(), "Работа")
        assertNull(store.saveQueue(queue))
        val a = LocalTask("Первая", queueId = queue.id)
        val b = LocalTask("Вторая")
        val c = LocalTask("Третья")
        for (task in listOf(a, b, c)) {
            assertNull(store.save(task))
            assertNull(store.plan(task.id, day))
        }
        assertNull(store.startFocus(b.id, day, now))
        val raw = prefs.getString("task:${b.id}", null)!!
        prefs.edit {
            putString("queue:${queue.id.key}", "{")
            putString("personal:${a.id}", "[\"$day\",\"-1\",\"\"]")
            putString("task:${b.id}", raw.replace("backlog", "unknown"))
            putInt("task:${UUID.randomUUID()}", 1)
            putString("task:1-1-1-1-1", raw)
            for (bad in listOf("[".repeat(40000), raw.dropLast(1), raw + "[]", raw.replace("Вторая", "\\ud800")))
                putString("task:${UUID.randomUUID()}", bad)
        }
        val before = prefs.all
        val restored = TaskStore(app)
        assertEquals(setOf(a.id, c.id), restored.items.map { it.id }.toSet())
        assertEquals(listOf(TaskQueue.inbox), restored.queues)
        assertEquals(QueueId.INBOX, restored.items.single { it.id == a.id }.queueId)
        assertEquals(PersonalTaskState(a.id), restored.state(a.id))
        assertNull(restored.focus)
        restored.assertDay(day, c)
        assertEquals(before, prefs.all)
        val d = LocalTask("Новая")
        assertNull(restored.save(d))
        assertNull(restored.plan(d.id, day))
        TaskStore(app).assertDay(day, c, d)
    }
}
