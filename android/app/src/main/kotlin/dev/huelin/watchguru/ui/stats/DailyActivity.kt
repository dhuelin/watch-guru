package dev.huelin.watchguru.ui.stats

import dev.huelin.watchguru.api.models.DayBucket
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * The activity grid on Stats: the last 26 weeks, one cell a day, a column a
 * week, darker where more was watched.
 *
 * Pure arithmetic over `WatchStats.byDay`, kept out of the composable so it can
 * be tested: which day lands in which cell is exactly the kind of thing that
 * is off by one without anybody noticing.
 */
internal object DailyActivity {

    /** Columns in the grid. 26 weeks is the server's window too. */
    const val WEEKS = 26

    /**
     * One day. [day] is null for the days after today in the current week,
     * which are drawn empty rather than as "nothing watched". [level] is 0 for
     * nothing, then 1 to 3 by how much compared with the busiest day.
     */
    data class Cell(val day: LocalDate?, val minutes: Long, val level: Int)

    /** The grid as columns of seven, oldest week first, each starting on [firstDayOfWeek]. */
    fun columns(byDay: List<DayBucket>, today: LocalDate, firstDayOfWeek: DayOfWeek): List<List<Cell>> {
        val minutesByDay = byDay.groupBy({ it.date }, { it.minutes }).mapValues { (_, values) -> values.sum() }
        val peak = (minutesByDay.values.maxOrNull() ?: 0L).coerceAtLeast(1L)
        val thisWeek = today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
        val first = thisWeek.minusWeeks((WEEKS - 1).toLong())

        return (0 until WEEKS).map { week ->
            (0 until 7).map { offset ->
                val date = first.plusDays((week * 7 + offset).toLong())
                if (date.isAfter(today)) {
                    Cell(day = null, minutes = 0, level = 0)
                } else {
                    val minutes = minutesByDay[date] ?: 0L
                    Cell(day = date, minutes = minutes, level = level(minutes, peak))
                }
            }
        }
    }

    /**
     * Thirds of the busiest day, so a single long binge does not make every
     * other day look like nothing.
     */
    fun level(minutes: Long, peak: Long): Int {
        if (minutes <= 0) return 0
        val share = minutes.toDouble() / peak
        return when {
            share > 2.0 / 3.0 -> 3
            share > 1.0 / 3.0 -> 2
            else -> 1
        }
    }

    fun activeDays(columns: List<List<Cell>>): Int = columns.flatten().count { it.minutes > 0 }

    fun totalDays(columns: List<List<Cell>>): Int = columns.flatten().count { it.day != null }
}
