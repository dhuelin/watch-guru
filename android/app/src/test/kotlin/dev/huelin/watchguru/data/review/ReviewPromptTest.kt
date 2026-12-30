package dev.huelin.watchguru.data.review

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewPromptTest {

    private class MapStore : ReviewPrompt.Store {
        val longs = mutableMapOf<String, Long>()
        val strings = mutableMapOf<String, String>()
        override fun getLong(key: String) = longs[key]
        override fun putLong(key: String, value: Long) { longs[key] = value }
        override fun getString(key: String) = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
    }

    private val store = MapStore()
    private var clock = 1_800_000_000_000L
    private fun days(n: Long) { clock += n * 86_400_000L }
    private fun prompt(version: String = "1.0", on: ReviewPrompt.Store = store) =
        ReviewPrompt(on, now = { clock }, version = version)

    /** Logged viewings, then the days past the minimum. */
    private fun use(logs: Int, days: Long = 4) {
        repeat(logs) { prompt().record() }
        days(days)
    }

    @Test
    fun `asks on Done at a happy moment after enough use, then not again soon`() {
        use(10)
        assertTrue(prompt().shouldAsk(9, null))
        assertFalse(prompt().shouldAsk(10, 30))
    }

    @Test
    fun `viewings closed with Next count too - 9 of them, then a Done`() {
        use(9)
        prompt().record()
        assertTrue(prompt().shouldAsk(null, 7))
    }

    @Test
    fun `a moment that is happy by itself keeps to the same limits`() {
        use(9)
        assertFalse(prompt().shouldAsk())
        prompt().record()
        assertTrue(prompt().shouldAsk())
        assertFalse(prompt().shouldAsk())
        assertFalse(prompt().shouldAsk(10, 30))
    }

    @Test
    fun `an unhappy moment never asks`() {
        use(10)
        assertFalse(prompt().shouldAsk(6, 3))
        assertFalse(prompt().shouldAsk(null, null))
        assertTrue(prompt().shouldAsk(null, 7))
    }

    @Test
    fun `too early - fewer than 10 logs or fewer than 3 days`() {
        use(9, days = 10)
        assertFalse(prompt().shouldAsk(10, null))
        use(3, days = 0)
        assertTrue(prompt().shouldAsk(10, null))

        val fresh = MapStore()
        repeat(12) { prompt(on = fresh).record() }
        days(2)
        assertFalse(prompt(on = fresh).shouldAsk(10, null))
    }

    @Test
    fun `a new version may ask again, but only 120 days after the last ask`() {
        use(10)
        assertTrue(prompt("1.0").shouldAsk(9, null))
        assertFalse(prompt("1.1").shouldAsk(9, null))
        days(121)
        assertTrue(prompt("1.1").shouldAsk(9, null))
    }

    @Test
    fun `the same version never asks twice, even after 120 days`() {
        use(10)
        assertTrue(prompt().shouldAsk(9, null))
        days(200)
        assertFalse(prompt().shouldAsk(9, null))
    }
}
