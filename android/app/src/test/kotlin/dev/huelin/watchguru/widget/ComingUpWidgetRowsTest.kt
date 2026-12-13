package dev.huelin.watchguru.widget

import dev.huelin.watchguru.api.models.ComingUpResponse
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** What the Coming up widget lists (#281). */
class ComingUpWidgetRowsTest {

    private fun episode(id: Long, title: Long, day: Int, watched: Boolean? = null) = ComingUpResponse(
        airDate = LocalDate.of(2026, 12, day),
        code = "S01E%02d".format(id),
        episodeId = id,
        episodeNumber = id.toInt(),
        kind = ComingUpResponse.Kind.EPISODE,
        primaryTitle = "Series $title",
        seasonNumber = 1,
        titleId = title,
        watched = watched,
    )

    @Test
    fun `days that passed drop off, so a cached answer still starts today`() {
        val rows = comingUpRows(
            listOf(episode(1, 7, 12), episode(2, 7, 13), episode(3, 9, 20)),
            today = LocalDate.of(2026, 12, 13),
        )
        assertEquals(listOf(2L, 3L), rows.map { it.first.episodeId })
    }

    @Test
    fun `one row per series per day, in day order, watched ones left out`() {
        val rows = comingUpRows(
            listOf(
                episode(4, 9, 15),
                episode(1, 7, 13),
                episode(2, 7, 13),
                episode(3, 8, 13, watched = true),
            ),
            today = LocalDate.of(2026, 12, 13),
        )
        assertEquals(listOf(7L, 9L), rows.map { it.first.titleId })
        assertEquals(2, rows.first().episodes.size)
    }
}
