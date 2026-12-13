package com.hermitech.cortexboard.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * Quick-add syntax for tasks. Tokens anywhere in the line:
 *   !0..!3        priority
 *   @list         list name
 *   ^today ^tod ^tomorrow ^tom ^mon..^sun ^+3d ^+2w ^2027-01-05   due date
 * Everything else is the title. Pure, so it is unit tested.
 */
object TaskSyntax {
    data class Parsed(val title: String, val priority: Int?, val list: String?, val due: LocalDate?)

    private val DAYS = mapOf(
        "mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY,
    )
    private val RELATIVE = Regex("^\\+(\\d{1,3})([dw])$")

    fun parse(text: String, today: LocalDate): Parsed {
        var priority: Int? = null
        var list: String? = null
        var due: LocalDate? = null
        val words = text.trim().split(Regex("\\s+")).filter { w ->
            when {
                w.length == 2 && w[0] == '!' && w[1] in '0'..'3' -> { priority = w[1] - '0'; false }
                w.length > 1 && w[0] == '@' -> { list = w.drop(1); false }
                w.length > 1 && w[0] == '^' -> {
                    val d = dueFrom(w.drop(1).lowercase(), today)
                    if (d != null) { due = d; false } else true
                }
                else -> true
            }
        }
        return Parsed(words.joinToString(" ").trim(), priority, list, due)
    }

    fun dueFrom(token: String, today: LocalDate): LocalDate? {
        when (token) {
            "today", "tod" -> return today
            "tomorrow", "tom" -> return today.plusDays(1)
        }
        DAYS[token.take(3)]?.takeIf { token.length == 3 || token.length >= 6 }?.let {
            // Next occurrence, never today: "^fri" on a Friday means next week's Friday.
            return today.with(TemporalAdjusters.next(it))
        }
        RELATIVE.matchEntire(token)?.let { m ->
            val n = m.groupValues[1].toLong()
            return if (m.groupValues[2] == "w") today.plusWeeks(n) else today.plusDays(n)
        }
        return runCatching { LocalDate.parse(token) }.getOrNull()
    }

    /** "overdue 3d", "today", "tomorrow", "in 4d", or the date when it is more than two weeks out. */
    fun dueLabel(due: Long, today: Long): String = when (val d = due - today) {
        in Long.MIN_VALUE..-1L -> "overdue ${-d}d"
        0L -> "due today"
        1L -> "due tomorrow"
        in 2L..14L -> "due in ${d}d"
        else -> "due ${LocalDate.ofEpochDay(due)}"
    }

    data class Buckets(val overdue: Int, val today: Int, val upcoming: Int, val undated: Int)

    fun buckets(tasks: List<TaskItem>, todayEpochDay: Long): Buckets {
        val open = tasks.filter { !it.done }
        return Buckets(
            overdue = open.count { it.due != null && it.due < todayEpochDay },
            today = open.count { it.due == todayEpochDay },
            upcoming = open.count { it.due != null && it.due > todayEpochDay },
            undated = open.count { it.due == null },
        )
    }

    /** Open tasks first; among them overdue, then by date, then priority; undated last. */
    fun ordered(tasks: List<TaskItem>): List<TaskItem> = tasks.sortedWith(
        compareBy<TaskItem> { it.done }
            .thenBy { it.due ?: Long.MAX_VALUE }
            .thenByDescending { it.priority }
            .thenByDescending { it.created }
    )
}
