package dev.huelin.watchguru.ui.home

import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.data.EpisodePlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** One row per series per day: a dropped season is one row with a range. */
class ComingUpGroupTest {

    private fun episode(id: Long, title: Long, season: Int, number: Int, day: Int,
                        kind: ComingUpResponse.Kind = ComingUpResponse.Kind.EPISODE) = ComingUpResponse(
        airDate = LocalDate.of(2026, 12, day),
        code = "S%02dE%02d".format(season, number),
        episodeId = id,
        episodeNumber = number,
        kind = kind,
        primaryTitle = "Series $title",
        seasonNumber = season,
        titleId = title,
    )

    @Test
    fun `a season dropped in one day is one row, days stay in order`() {
        val byDay = ComingUpViewModel.group(listOf(
            episode(1, 7, 2, 1, 12, ComingUpResponse.Kind.SEASON_PREMIERE),
            episode(2, 7, 2, 2, 12),
            episode(3, 7, 2, 8, 12, ComingUpResponse.Kind.SEASON_FINALE),
            episode(4, 9, 1, 3, 12),
            episode(5, 7, 2, 9, 19),
        ))
        assertEquals(listOf(LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 19)), byDay.keys.toList())
        val drop = byDay.getValue(LocalDate.of(2026, 12, 12))
        assertEquals(2, drop.size)
        assertEquals(3, drop[0].episodes.size)
        assertEquals(EpisodePlace(2, 1) to EpisodePlace(2, 8), drop[0].range)
        assertEquals(ComingUpResponse.Kind.SEASON_PREMIERE, drop[0].kind)
        assertNull(drop[1].range)
    }
}
