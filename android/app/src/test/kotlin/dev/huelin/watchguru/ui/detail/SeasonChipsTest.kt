package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.SeasonResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The season chips on the title screen: their order, and which carry a tick. */
class SeasonChipsTest {

    private fun season(number: Int, aired: Int = 3, watched: Int = 0) = SeasonResponse(
        airedEpisodes = aired,
        episodes = emptyList(),
        id = number.toLong(),
        seasonNumber = number,
        watchedEpisodes = watched,
    )

    @Test
    fun `specials come after the main run`() {
        val ordered = orderedSeasons(listOf(season(0), season(1), season(2)))
        assertEquals(listOf(1, 2, 0), ordered.map { it.seasonNumber })
    }

    @Test
    fun `a season is finished once every aired episode is watched`() {
        assertTrue(season(1, aired = 3, watched = 3).isFinished())
        assertFalse(season(1, aired = 3, watched = 2).isFinished())
    }

    @Test
    fun `a season with nothing aired is not finished`() {
        assertFalse(season(3, aired = 0, watched = 0).isFinished())
    }
}
