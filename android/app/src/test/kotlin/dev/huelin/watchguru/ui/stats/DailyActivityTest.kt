package dev.huelin.watchguru.ui.stats

import dev.huelin.watchguru.api.models.DayBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class DailyActivityTest {

    /** Wednesday 9 December 2026. */
    private val today = LocalDate.of(2026, 12, 9)

    @Test
    fun `26 columns of 7, the last one this week from Monday`() {
        val columns = DailyActivity.columns(emptyList(), today, DayOfWeek.MONDAY)

        assertEquals(26, columns.size)
        assertTrue(columns.all { it.size == 7 })
        assertEquals(LocalDate.of(2026, 12, 7), columns.last().first().day)
        // Thursday to Sunday of this week have not happened yet.
        assertTrue(columns.last().takeLast(4).all { it.day == null })
        assertEquals(25 * 7 + 3, DailyActivity.totalDays(columns))
    }

    @Test
    fun `a day from the API lands on its cell`() {
        val columns = DailyActivity.columns(
            listOf(
                DayBucket(date = LocalDate.of(2026, 12, 9), minutes = 90, viewings = 1),
                DayBucket(date = LocalDate.of(2026, 12, 8), minutes = 30, viewings = 1),
            ),
            today,
            DayOfWeek.MONDAY,
        )
        val thisWeek = columns.last()

        assertEquals(90L, thisWeek[2].minutes)
        assertEquals(3, thisWeek[2].level)
        assertEquals(30L, thisWeek[1].minutes)
        assertEquals(2, DailyActivity.activeDays(columns))
    }

    @Test
    fun `a Sunday-first week starts the last column on Sunday`() {
        val columns = DailyActivity.columns(emptyList(), today, DayOfWeek.SUNDAY)

        assertEquals(LocalDate.of(2026, 12, 6), columns.last().first().day)
        assertNull(columns.last()[4].day)
    }

    @Test
    fun `levels are thirds of the busiest day`() {
        assertEquals(0, DailyActivity.level(0, 300))
        assertEquals(1, DailyActivity.level(50, 300))
        assertEquals(2, DailyActivity.level(150, 300))
        assertEquals(3, DailyActivity.level(300, 300))
    }
}
