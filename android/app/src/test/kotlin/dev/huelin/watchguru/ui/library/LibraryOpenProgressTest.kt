package dev.huelin.watchguru.ui.library

import dev.huelin.watchguru.api.models.SeriesProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.OffsetDateTime

/**
 * A Watched series shows its progress again once an episode aired since
 * (#401); otherwise it keeps its check.
 */
class LibraryOpenProgressTest {

    private fun series(
        status: WatchlistItemResponse.Status,
        watched: Int,
        aired: Int,
        next: Pair<Int, Int>? = null,
    ) = WatchlistItemResponse(
        addedAt = OffsetDateTime.parse("2026-01-01T12:00:00Z"),
        favorite = false,
        id = 1,
        priority = 0,
        status = status,
        title = TitleResponse(
            availability = emptyList(),
            genres = emptyList(),
            id = 1,
            primaryTitle = "Severance",
            providerId = 1,
            titleType = TitleResponse.TitleType.TV_SERIES,
        ),
        progress = SeriesProgress(
            airedEpisodes = aired,
            percentComplete = if (aired == 0) 0 else watched * 100 / aired,
            watchedEpisodes = watched,
            nextSeasonNumber = next?.first,
            nextEpisodeNumber = next?.second,
        ),
    )

    @Test
    fun `a series under way shows its progress`() {
        val item = series(WatchlistItemResponse.Status.WATCHING, watched = 3, aired = 10, next = 1 to 4)

        assertEquals(3, item.openProgress()?.watchedEpisodes)
        assertEquals(false, item.hasNewEpisode())
    }

    @Test
    fun `a watched series keeps its check`() {
        val item = series(WatchlistItemResponse.Status.COMPLETED, watched = 10, aired = 10)

        assertNull(item.openProgress())
        assertEquals(false, item.hasNewEpisode())
    }

    @Test
    fun `a watched series with a new episode shows it`() {
        val returned = series(WatchlistItemResponse.Status.COMPLETED, watched = 10, aired = 11, next = 2 to 1)

        assertEquals(11, returned.openProgress()?.airedEpisodes)
        assertEquals(true, returned.openProgress()?.hasNext())
        assertEquals(true, returned.hasNewEpisode())
    }

    @Test
    fun `nothing aired shows no progress`() {
        assertNull(series(WatchlistItemResponse.Status.WATCHLIST, watched = 0, aired = 0).openProgress())
    }
}
