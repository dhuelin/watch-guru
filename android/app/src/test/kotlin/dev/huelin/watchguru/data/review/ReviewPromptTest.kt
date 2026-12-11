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

    private var clock = 1_800_000_000_000L
    private fun days(n: Long) { clock += n * 86_400_000L }
    private fun prompt(store: ReviewPrompt.Store, version: String = "1.0") =
        ReviewPrompt(store, now = { clock }, version = version)

    private fun warmUp(prompt: ReviewPrompt) {
        repeat(9) { prompt.logClosed(null, null) }
        days(4)
    }

    @Test
    fun `asks after enough use at a happy moment, then not again soon`() {
        val p = prompt(MapStore())
        warmUp(p)
        assertTrue(p.logClosed(9, null))
        assertFalse(p.logClosed(10, 30))
    }

    @Test
    fun `an unhappy moment never asks`() {
        val p = prompt(MapStore())
        warmUp(p)
        assertFalse(p.logClosed(6, 3))
        assertTrue(p.logClosed(null, 7))
    }

    @Test
    fun `too early - fewer than 10 logs or fewer than 3 days`() {
        val p = prompt(MapStore())
        assertFalse(p.logClosed(10, null))
        repeat(12) { p.logClosed(null, null) }
        assertFalse(p.logClosed(10, null))
        days(3)
        assertTrue(p.logClosed(10, null))
    }

    @Test
    fun `a new version may ask again, but only 120 days after the last ask`() {
        val store = MapStore()
        val first = prompt(store, "1.0")
        warmUp(first)
        assertTrue(first.logClosed(9, null))
        val next = prompt(store, "1.1")
        assertFalse(next.logClosed(9, null))
        days(121)
        assertTrue(next.logClosed(9, null))
    }
}
