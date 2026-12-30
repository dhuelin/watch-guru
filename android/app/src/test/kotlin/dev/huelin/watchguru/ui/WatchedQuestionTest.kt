package dev.huelin.watchguru.ui

import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.api.models.SeriesProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.ui.components.WatchedQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.OffsetDateTime

/** When "Watched" asks first, and what it says it will do (#415). */
class WatchedQuestionTest {

    private var ids = 0L

    private fun item(
        name: String,
        watched: Int,
        aired: Int,
        status: WatchlistItemResponse.Status = WatchlistItemResponse.Status.WATCHING,
    ) = item(name, status, TitleResponse.TitleType.TV_SERIES, SeriesProgress(aired, 0, watched))

    private fun item(
        name: String,
        status: WatchlistItemResponse.Status,
        type: TitleResponse.TitleType,
        progress: SeriesProgress?,
    ) = WatchlistItemResponse(
        addedAt = OffsetDateTime.parse("2026-12-01T20:00:00Z"),
        favorite = false,
        id = ++ids,
        priority = 0,
        status = status,
        title = TitleResponse(
            availability = emptyList(), genres = emptyList(), id = ids,
            primaryTitle = name, providerId = ids, titleType = type,
        ),
        progress = progress,
    )

    private fun film(name: String) =
        item(name, WatchlistItemResponse.Status.WATCHLIST, TitleResponse.TitleType.MOVIE, null)

    @Test
    fun `one series is asked about by name, with what it would tick`() = assertEquals(
        WatchedQuestion(titles = 1, name = "Severance", episodes = 12),
        WatchedQuestion.of(listOf(item("Severance", watched = 7, aired = 19))),
    )

    @Test
    fun `films, a finished series and the last episode of one need no question`() {
        assertNull(WatchedQuestion.of(listOf(film("Heat"), film("Alien"))))
        assertNull(WatchedQuestion.of(listOf(item("Dark", watched = 26, aired = 26))))
        assertNull(WatchedQuestion.of(listOf(item("Dark", watched = 25, aired = 26))))
        assertNull(WatchedQuestion.of(emptyList()))
    }

    @Test
    fun `several are counted together, without those already Watched`() = assertEquals(
        WatchedQuestion(titles = 3, name = null, episodes = 15),
        WatchedQuestion.of(
            listOf(
                item("Severance", watched = 7, aired = 19),
                item("Dark", watched = 23, aired = 26),
                film("Heat"),
                // Watched, with a new season out: the status does not change.
                item("Silo", watched = 10, aired = 20, status = WatchlistItemResponse.Status.COMPLETED),
            ),
        ),
    )

    @Test
    fun `one series among titles already Watched is the one asked about`() = assertEquals(
        "Severance",
        WatchedQuestion.of(
            listOf(
                item("Severance", watched = 7, aired = 19),
                item("Silo", watched = 20, aired = 20, status = WatchlistItemResponse.Status.COMPLETED),
            ),
        )?.name,
    )

    private fun hit(name: String, type: SearchHit.TitleType, status: LibraryEntry.Status?) = SearchHit(
        providerId = ++ids, title = name, titleType = type,
        library = status?.let { LibraryEntry(itemId = ids, status = it) },
    )

    private fun ask(vararg hits: SearchHit) = WatchedQuestion.of(hits.toList()) { it.library?.status?.value }

    @Test
    fun `in Search a series under way is asked about, one never started is not`() {
        val series = SearchHit.TitleType.TV_SERIES
        assertEquals(
            WatchedQuestion(titles = 1, name = "Severance", episodes = null),
            ask(hit("Severance", series, LibraryEntry.Status.WATCHING)),
        )
        assertNull(ask(hit("Severance", series, null)))
        assertNull(ask(hit("Severance", series, LibraryEntry.Status.WATCHLIST)))
        assertNull(ask(hit("Severance", series, LibraryEntry.Status.COMPLETED)))
        assertNull(ask(hit("Heat", SearchHit.TitleType.MOVIE, LibraryEntry.Status.DROPPED)))
        assertEquals(
            WatchedQuestion(titles = 2, name = null, episodes = null),
            ask(hit("Severance", series, LibraryEntry.Status.ON_HOLD), hit("Heat", SearchHit.TitleType.MOVIE, null)),
        )
    }
}
