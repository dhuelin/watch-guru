package dev.huelin.watchguru.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The days Coming up asks for: the whole of this month's grid, within the server's limit. */
class ComingUpWindowTest {

    @Test
    fun `a Monday-first locale starts on the Monday before the 1st`() {
        // 1 December 2026 is a Tuesday.
        val window = ComingUpViewModel.window(LocalDate.of(2026, 12, 9), Locale.GERMANY)
        assertEquals(LocalDate.of(2026, 11, 30), window.start)
        assertEquals(ComingUpViewModel.WINDOW_DAYS - 1, ChronoUnit.DAYS.between(window.start, window.endInclusive))
    }

    @Test
    fun `a Sunday-first locale starts on the Sunday before the 1st, and today is inside`() {
        val today = LocalDate.of(2026, 12, 9)
        val window = ComingUpViewModel.window(today, Locale.US)
        assertEquals(LocalDate.of(2026, 11, 29), window.start)
        assertTrue(today in window)
    }

    @Test
    fun `a month starting on the first weekday starts on the 1st itself`() {
        // 1 June 2026 is a Monday.
        assertEquals(LocalDate.of(2026, 6, 1), ComingUpViewModel.window(LocalDate.of(2026, 6, 20), Locale.GERMANY).start)
    }
}
