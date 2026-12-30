package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.SeasonResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** What the sheet after a mark says an episode completed (#482). The same cases as on iOS. */
class MilestoneTest {

    private val today = LocalDate.of(2026, 12, 22)

    /** Seasons by number, their episodes numbered from 1. */
    private fun season(number: Int, vararg episodes: Episode) = SeasonResponse(
        airedEpisodes = episodes.count { it.airsIn != null && it.airsIn <= 0 },
        episodes = episodes.mapIndexed { index, episode ->
            EpisodeResponse(
                aired = episode.airsIn != null && episode.airsIn <= 0,
                code = "S%02dE%02d".format(number, index + 1),
                episodeNumber = index + 1,
                id = number * 100L + index + 1,
                seasonNumber = number,
                watchCount = if (episode.watched) 1 else 0,
                watched = episode.watched,
                airDate = episode.airsIn?.let { today.plusDays(it) },
            )
        },
        id = number.toLong(),
        seasonNumber = number,
        watchedEpisodes = episodes.count { it.watched },
    )

    private class Episode(val airsIn: Long?, val watched: Boolean = false)

    private val seen = Episode(-9, watched = true)
    private val unseen = Episode(-9)

    private fun after(episodeId: Long, status: String?, vararg seasons: SeasonResponse) =
        Milestone.after(episodeId, seasons.toList(), status, today)

    @Test
    fun `the last episode of a season, with the next season to start`() {
        val milestone = after(102, "Returning Series", season(1, seen, seen), season(2, Episode(12), Episode(19)))
        assertEquals(Milestone.Kind.Season(1), milestone?.kind)
        assertEquals(NextAiring(2, premiere = true, day = today.plusDays(12), daysAway = 12), milestone?.next)
    }

    @Test
    fun `the last episode of a season, with the next one out already`() {
        val milestone = after(102, "Returning Series", season(1, seen, seen), season(2, unseen, Episode(5)))
        assertEquals(Milestone(Milestone.Kind.Season(1)), milestone)
    }

    @Test
    fun `an ended series is watched whole, whatever is left of the specials`() {
        val seasons = arrayOf(season(0, unseen), season(1, seen, seen), season(2, seen))
        assertEquals(Milestone(Milestone.Kind.Series), after(201, "Ended", *seasons))
        assertEquals(Milestone(Milestone.Kind.Series), after(201, "Canceled", *seasons))
        // One that goes on may only have finished its season.
        assertEquals(Milestone(Milestone.Kind.Season(2)), after(201, "Returning Series", *seasons))
        assertEquals(Milestone(Milestone.Kind.Season(2)), after(201, null, *seasons))
    }

    @Test
    fun `an ended series with a gap further back is only a season`() {
        assertEquals(
            Milestone(Milestone.Kind.Season(2)),
            after(201, "Ended", season(1, seen, unseen), season(2, seen)),
        )
    }

    @Test
    fun `caught up while the season is still running`() {
        val milestone = after(102, "Returning Series", season(1, seen, Episode(0, watched = true), Episode(7)))
        assertEquals(Milestone.Kind.CaughtUp, milestone?.kind)
        // The next one, not today's, which is watched.
        assertEquals(7L, milestone?.next?.daysAway)
    }

    @Test
    fun `an episode without a date keeps its season open`() {
        assertEquals(Milestone(Milestone.Kind.CaughtUp), after(101, "Ended", season(1, seen, Episode(null))))
    }

    @Test
    fun `nothing in the middle of a season, for a special, or once the mark is gone`() {
        assertNull(after(101, "Returning Series", season(1, seen, unseen)))
        assertNull(after(1, "Ended", season(0, seen), season(1, seen)))
        assertNull(after(102, "Ended", season(1, seen, unseen)))
    }
}
