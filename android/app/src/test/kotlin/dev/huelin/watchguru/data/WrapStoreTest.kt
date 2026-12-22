package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** When Up Next shows last month's wrap, and what hiding it remembers (#257). */
class WrapStoreTest {

    @Test
    fun `shows in the first week only`() {
        assertTrue(WrapStore.isShown(LocalDate.of(2026, 12, 1)))
        assertTrue(WrapStore.isShown(LocalDate.of(2026, 12, 7)))
        assertFalse(WrapStore.isShown(LocalDate.of(2026, 12, 8)))
        assertFalse(WrapStore.isShown(LocalDate.of(2026, 12, 31)))
    }

    @Test
    fun `hiding remembers that month`() {
        assertEquals("2026-03", WrapStore.key(2026, 3))
    }

    @Test
    fun `expects the phone's previous month`() {
        assertEquals("2026-11", WrapStore.previousMonthKey(LocalDate.of(2026, 12, 1)))
        assertEquals("2026-12", WrapStore.previousMonthKey(LocalDate.of(2027, 1, 3)))
    }
}
