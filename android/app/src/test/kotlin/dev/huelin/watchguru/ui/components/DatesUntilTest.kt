package dev.huelin.watchguru.ui.components

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The last day a viewing can be given (#611). */
class DatesUntilTest {

    private val today = LocalDate.of(2026, 12, 30)
    private val dates = DatesUntil(today)

    private fun LocalDate.picked() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test
    fun `today and before, not tomorrow`() {
        assertTrue(dates.isSelectableDate(today.picked()))
        assertTrue(dates.isSelectableDate(LocalDate.of(1995, 12, 15).picked()))
        assertFalse(dates.isSelectableDate(today.plusDays(1).picked()))
        assertTrue(dates.isSelectableYear(2026))
        assertFalse(dates.isSelectableYear(2027))
    }
}
