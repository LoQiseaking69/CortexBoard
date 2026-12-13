package com.hermitech.cortexboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class TaskSyntaxTest {
    private val friday = LocalDate.of(2027, 3, 12) // a Friday

    @Test fun parsesPriorityListAndDue() {
        val p = TaskSyntax.parse("!3 ship   the build @launch ^tom", friday)
        assertEquals("ship the build", p.title)
        assertEquals(3, p.priority)
        assertEquals("launch", p.list)
        assertEquals(friday.plusDays(1), p.due)
    }

    @Test fun weekdaysMeanTheNextOneNeverToday() {
        assertEquals(LocalDate.of(2027, 3, 19), TaskSyntax.dueFrom("fri", friday))
        assertEquals(LocalDate.of(2027, 3, 15), TaskSyntax.dueFrom("monday", friday))
        assertNull(TaskSyntax.dueFrom("mo", friday))
    }

    @Test fun relativeAndIsoDates() {
        assertEquals(friday.plusDays(3), TaskSyntax.dueFrom("+3d", friday))
        assertEquals(friday.plusWeeks(2), TaskSyntax.dueFrom("+2w", friday))
        assertEquals(LocalDate.of(2027, 1, 5), TaskSyntax.dueFrom("2027-01-05", friday))
        assertEquals(friday, TaskSyntax.dueFrom("today", friday))
    }

    @Test fun unknownTokensStayInTheTitle() {
        val p = TaskSyntax.parse("email ^bob about !9 @", friday)
        assertEquals("email ^bob about !9 @", p.title)
        assertNull(p.priority); assertNull(p.list); assertNull(p.due)
    }

    @Test fun bucketsAndOrdering() {
        val t = friday.toEpochDay()
        val tasks = listOf(
            TaskItem(id = 1, title = "undated", created = 1),
            TaskItem(id = 2, title = "late", due = t - 2, created = 2),
            TaskItem(id = 3, title = "today low", due = t, priority = 1, created = 3),
            TaskItem(id = 4, title = "today high", due = t, priority = 3, created = 4),
            TaskItem(id = 5, title = "done late", due = t - 5, done = true, created = 5),
            TaskItem(id = 6, title = "next week", due = t + 7, created = 6),
        )
        assertEquals(TaskSyntax.Buckets(overdue = 1, today = 2, upcoming = 1, undated = 1), TaskSyntax.buckets(tasks, t))
        assertEquals(listOf(2L, 4L, 3L, 6L, 1L, 5L), TaskSyntax.ordered(tasks).map { it.id })
    }

    @Test fun dueLabels() {
        assertEquals("overdue 2d", TaskSyntax.dueLabel(8, 10))
        assertEquals("due today", TaskSyntax.dueLabel(10, 10))
        assertEquals("due tomorrow", TaskSyntax.dueLabel(11, 10))
        assertEquals("due in 5d", TaskSyntax.dueLabel(15, 10))
        assertEquals("due ${LocalDate.ofEpochDay(40)}", TaskSyntax.dueLabel(40, 10))
    }
}
