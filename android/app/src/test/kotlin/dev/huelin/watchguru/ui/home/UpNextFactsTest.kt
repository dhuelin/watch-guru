package dev.huelin.watchguru.ui.home

import dev.huelin.watchguru.api.models.UpNextResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** What Up Next says about a series besides its episode (#482). */
class UpNextFactsTest {

    private val today = LocalDate.of(2026, 12, 30)

    private fun card(watched: Int = 3, aired: Int = 10, airDate: LocalDate? = null) = UpNextResponse(
        airedEpisodes = aired, nextEpisodeCode = "S01E04", nextEpisodeId = 4,
        primaryTitle = "Severance", titleId = 1, watchedEpisodes = watched, nextEpisodeAirDate = airDate,
    )

    @Test
    fun `counts what is left, without the one just marked`() {
        assertEquals(7, card().leftWith(done = false))
        assertEquals(6, card().leftWith(done = true))
        assertEquals(0, card(watched = 9).leftWith(done = true))
        assertEquals(0, card(watched = 0, aired = 0).leftWith(done = false))
    }

    @Test
    fun `an episode is new for a week`() {
        assertTrue(card(airDate = today).isNew(today))
        assertTrue(card(airDate = today.minusDays(6)).isNew(today))
        assertFalse(card(airDate = today.minusDays(7)).isNew(today))
        // A server from before the date was sent.
        assertFalse(card(airDate = null).isNew(today))
    }
}
