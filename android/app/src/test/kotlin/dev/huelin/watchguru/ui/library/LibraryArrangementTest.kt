package dev.huelin.watchguru.ui.library

import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.LibrarySort
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.Locale

/** The Library's search and order on Android (#461), with the cases of iOS's LibrarySortTests. */
class LibraryArrangementTest {

    private fun item(
        id: Long,
        name: String,
        rating: String? = null,
        released: LocalDate? = null,
        original: String? = null,
        anime: Boolean? = null,
    ) = WatchlistItemResponse(
        addedAt = OffsetDateTime.parse("2026-12-30T10:00:00Z"),
        favorite = false,
        id = id,
        priority = 0,
        status = WatchlistItemResponse.Status.WATCHLIST,
        title = TitleResponse(
            availability = emptyList(),
            genres = emptyList(),
            id = id,
            primaryTitle = name,
            providerId = id,
            titleType = TitleResponse.TitleType.MOVIE,
            releaseDate = released,
            originalTitle = original,
            anime = anime,
        ),
        userRating = rating?.let(::BigDecimal),
    )

    private val items = listOf(
        item(1, "Severance", rating = "9.0", released = LocalDate.of(2022, 2, 18)),
        item(2, "alien", released = LocalDate.of(1979, 5, 25)),
        item(3, "Élite", rating = "7", original = "Las Encinas", anime = true),
    )

    private fun ids(sort: LibrarySort, query: String = "", animeOnly: Boolean = false, of: List<WatchlistItemResponse> = items) =
        of.arranged(sort, query, animeOnly, Locale.ENGLISH).map { it.id }

    @Test
    fun `recently added keeps the server's order`() = assertEquals(listOf(1L, 2L, 3L), ids(LibrarySort.RECENTLY_ADDED))

    @Test
    fun `the title ignores case and sorts an accent with its letter`() =
        assertEquals(listOf(2L, 3L, 1L), ids(LibrarySort.TITLE))

    @Test
    fun `a sequel's number is read as a number`() =
        assertEquals(listOf(2L, 1L), ids(LibrarySort.TITLE, of = listOf(item(1, "Rocky 10"), item(2, "Rocky 2"))))

    @Test
    fun `rated first, highest first, then unrated`() = assertEquals(listOf(1L, 3L, 2L), ids(LibrarySort.RATING))

    @Test
    fun `newest release first, then undated`() =
        assertEquals(listOf(1L, 2L, 3L), ids(LibrarySort.RELEASE_DATE, of = items.reversed()))

    @Test
    fun `a search finds part of a title in any case, without its accents, and the original title`() {
        assertEquals(listOf(2L), ids(LibrarySort.TITLE, "LIE"))
        assertEquals(listOf(3L), ids(LibrarySort.TITLE, "elite"))
        assertEquals(listOf(3L), ids(LibrarySort.TITLE, "encinas"))
        assertEquals(3, ids(LibrarySort.TITLE, "  ").size)
        assertEquals(emptyList<Long>(), ids(LibrarySort.TITLE, "xyz"))
    }

    @Test
    fun `the anime chip and the search work together`() {
        assertEquals(listOf(3L), ids(LibrarySort.TITLE, "l", animeOnly = true))
        assertEquals(emptyList<Long>(), ids(LibrarySort.TITLE, "severance", animeOnly = true))
    }
}
