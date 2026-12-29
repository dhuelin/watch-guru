package dev.huelin.watchguru.widget

import androidx.compose.ui.unit.dp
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

/** How many list rows a widget holds, at the user's font size (#281). */
class RowsThatFitTest {

    @Test
    fun `larger text means taller rows and fewer of them`() {
        val normal = rowHeight(36.dp, textSp = 26f, extra = 0.dp, gap = 6.dp, fontScale = 1f)
        val large = rowHeight(36.dp, textSp = 26f, extra = 0.dp, gap = 6.dp, fontScale = 1.3f)
        assertEquals(42f, normal.value, 0.01f)
        assertEquals(true, large > normal)
        val height = 200.dp
        assertEquals(true, rowsThatFit(height, headingHeight(1.3f), large) < rowsThatFit(height, headingHeight(1f), normal))
    }

    @Test
    fun `always at least one row`() {
        assertEquals(1, rowsThatFit(60.dp, headingHeight(2f), 80.dp))
    }

    @Test
    fun `Up next lists a second series as soon as there is room for it`() {
        assertEquals(1, upNextRowsThatFit(155.dp, fontScale = 1f))
        assertEquals(2, upNextRowsThatFit(165.dp, fontScale = 1f))
        assertEquals(1, upNextRowsThatFit(165.dp, fontScale = 2f))
    }
}
