package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.SeasonResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which episodes the "also mark the ones before" offer counts.
 *
 * It has to agree with what "mark all up to here" fills on the server, or
 * the number it promises is not the number it marks.
 */
class CatchUpOfferTest {

    private fun episode(season: Int, number: Int, watched: Boolean = false, aired: Boolean = true) =
        EpisodeResponse(
            aired = aired,
            code = "S%02dE%02d".format(season, number),
            episodeNumber = number,
            id = season * 100L + number,
            seasonNumber = season,
            watchCount = if (watched) 1 else 0,
            watched = watched,
        )

    private fun season(number: Int, vararg episodes: EpisodeResponse) = SeasonResponse(
        airedEpisodes = episodes.count { it.aired },
        episodes = episodes.toList(),
        id = number.toLong(),
        seasonNumber = number,
        watchedEpisodes = episodes.count { it.watched },
    )

    private val seasons = listOf(
        season(0, episode(0, 1), episode(0, 2)),
        season(1, episode(1, 1, watched = true), episode(1, 2), episode(1, 3)),
        season(2, episode(2, 1), episode(2, 2), episode(2, 3), episode(2, 4, aired = false)),
    )

    @Test
    fun `counts unwatched episodes in earlier seasons and earlier in this one`() {
        assertEquals(4, TitleDetailViewModel.earlierUnwatched(episode(2, 3), seasons))
    }

    @Test
    fun `nothing before the first unwatched episode`() {
        assertEquals(0, TitleDetailViewModel.earlierUnwatched(episode(1, 2), seasons))
    }

    @Test
    fun `specials are never counted, nor offered for`() {
        assertEquals(2, TitleDetailViewModel.earlierUnwatched(episode(2, 1), seasons))
        assertEquals(0, TitleDetailViewModel.earlierUnwatched(episode(0, 2), seasons))
    }

    @Test
    fun `episodes that have not aired are not counted`() {
        val gap = listOf(season(1, episode(1, 1, aired = false), episode(1, 2)))
        assertEquals(0, TitleDetailViewModel.earlierUnwatched(episode(1, 2), gap))
    }
}
