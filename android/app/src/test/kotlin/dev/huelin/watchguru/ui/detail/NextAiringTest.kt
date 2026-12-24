package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.SeasonResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** Which episode the title screen's countdown is about (#384). */
class NextAiringTest {

    private val today = LocalDate.of(2026, 12, 22)

    private fun episode(season: Int, number: Int, airDate: LocalDate?, aired: Boolean = false) =
        EpisodeResponse(
            aired = aired,
            code = "S%02dE%02d".format(season, number),
            episodeNumber = number,
            id = season * 100L + number,
            seasonNumber = season,
            watchCount = 0,
            watched = false,
            airDate = airDate,
        )

    private fun season(number: Int, vararg episodes: EpisodeResponse) = SeasonResponse(
        airedEpisodes = episodes.count { it.aired },
        episodes = episodes.toList(),
        id = number.toLong(),
        seasonNumber = number,
        watchedEpisodes = 0,
    )

    @Test
    fun `the earliest episode still to air`() {
        val seasons = listOf(
            season(1, episode(1, 1, today.minusDays(7), aired = true), episode(1, 2, today.plusDays(3)), episode(1, 3, today.plusDays(10))),
        )
        assertEquals(NextAiring(1, premiere = false, day = today.plusDays(3), daysAway = 3), NextAiring.find(seasons, today))
    }

    @Test
    fun `a season's first episode is a premiere`() {
        val seasons = listOf(
            season(1, episode(1, 1, today.minusDays(300), aired = true)),
            season(2, episode(2, 1, today.plusDays(1)), episode(2, 2, today.plusDays(8))),
        )
        assertEquals(NextAiring(2, premiere = true, day = today.plusDays(1), daysAway = 1), NextAiring.find(seasons, today))
    }

    @Test
    fun `specials, undated and past episodes are left out`() {
        val seasons = listOf(
            season(0, episode(0, 5, today.plusDays(1))),
            season(1, episode(1, 1, null), episode(1, 2, today.minusDays(1))),
        )
        assertNull(NextAiring.find(seasons, today))
    }

    @Test
    fun `today's episode counts all day, whatever the server's aired says`() {
        // The server's day turns at UTC midnight, before or after the person's.
        assertEquals(0L, NextAiring.find(listOf(season(1, episode(1, 4, today, aired = true))), today)?.daysAway)
        assertEquals(1L, NextAiring.find(listOf(season(1, episode(1, 5, today.plusDays(1), aired = true))), today)?.daysAway)
        assertNull(NextAiring.find(listOf(season(1, episode(1, 3, today.minusDays(1)))), today))
    }
}
