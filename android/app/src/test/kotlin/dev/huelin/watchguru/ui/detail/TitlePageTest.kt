package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.SeasonResponse
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.TitleProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.data.offline.PendingMutation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the title screen shows for a change before the server has said anything (#413, #414). */
class TitlePageTest {

    // MARK: - One episode

    @Test
    fun `a tick shows on the row, in the season's count and in the progress`() {
        val page = page(watched = setOf(101)).with(TitleChange.Episode(102, watched = true))

        assertTrue(page.episode(102).watched)
        assertEquals(1, page.episode(102).watchCount)
        assertEquals(2, page.season(1).watchedEpisodes)
        assertEquals(2, page.progress?.watchedEpisodes)
        assertEquals(40, page.progress?.percentComplete)
        assertEquals(103L, page.progress?.nextEpisodeId)
        assertEquals("S01E03", page.progress?.nextEpisodeCode)
    }

    @Test
    fun `the same tick twice counts once`() {
        val once = page(watched = setOf(101)).with(TitleChange.Episode(102, watched = true))
        assertSame(once, once.with(TitleChange.Episode(102, watched = true)))
    }

    @Test
    fun `after a skipped episode the next one is the one after the tick, not the gap`() {
        // The server's rule: whoever watched S02E01 means to go on from there.
        val page = page(watched = setOf(101)).with(TitleChange.Episode(201, watched = true))
        assertEquals(202L, page.progress?.nextEpisodeId)
    }

    @Test
    fun `after the last episode there is nothing next, whatever gaps are left`() {
        val page = page(watched = setOf(101)).with(TitleChange.Episode(202, watched = true))
        assertNull(page.progress?.nextEpisodeId)
        assertNull(page.progress?.nextEpisodeCode)
    }

    @Test
    fun `with only watched ones after it, the first gap is next`() {
        val page = page(watched = setOf(101, 201, 202)).with(TitleChange.Episode(103, watched = true))
        assertEquals(102L, page.progress?.nextEpisodeId)
    }

    @Test
    fun `a special counts in its own season only`() {
        val page = page(watched = setOf(101)).with(TitleChange.Episode(1, watched = true))
        assertEquals(1, page.season(0).watchedEpisodes)
        assertEquals(1, page.progress?.watchedEpisodes)
        assertEquals(102L, page.progress?.nextEpisodeId)
    }

    @Test
    fun `an episode that has not aired is not ticked`() {
        val before = page()
        assertSame(before, before.with(TitleChange.Episode(203, watched = true)))
    }

    @Test
    fun `unticking the last one ticked makes it the next again`() {
        val before = page(watched = setOf(101))
        val after = before
            .with(TitleChange.Episode(102, watched = true))
            .with(TitleChange.Episode(102, watched = false))
        assertEquals(before, after)
    }

    @Test
    fun `unticking an earlier one leaves the next where it is`() {
        val page = page(watched = setOf(101, 102)).with(TitleChange.Episode(101, watched = false))
        assertFalse(page.episode(101).watched)
        assertEquals(1, page.progress?.watchedEpisodes)
        assertEquals(103L, page.progress?.nextEpisodeId)
    }

    @Test
    fun `unticking the finale of a finished series offers it again`() {
        val page = page(watched = setOf(101, 102, 103, 201, 202)).with(TitleChange.Episode(202, watched = false))
        assertEquals(202L, page.progress?.nextEpisodeId)
        assertEquals(80, page.progress?.percentComplete)
    }

    @Test
    fun `a tick far ahead taken back offers the one after the last still ticked`() {
        val page = page(watched = setOf(101))
            .with(TitleChange.Episode(201, watched = true))
            .with(TitleChange.Episode(201, watched = false))
        assertEquals(102L, page.progress?.nextEpisodeId)
    }

    @Test
    fun `unticking the only one offers the first`() {
        val page = page(watched = setOf(103)).with(TitleChange.Episode(103, watched = false))
        assertEquals(101L, page.progress?.nextEpisodeId)
    }

    // MARK: - Many at once

    @Test
    fun `up to here ticks the main run before it, and no special`() {
        val page = page().with(TitleChange.UpTo(201))
        assertEquals(setOf(101L, 102L, 103L, 201L), page.watched())
        assertEquals(202L, page.progress?.nextEpisodeId)
    }

    @Test
    fun `up to a special ticks nothing, as on the server`() {
        val before = page()
        assertSame(before, before.with(TitleChange.UpTo(1)))
    }

    @Test
    fun `a season ticks what has aired of it`() {
        val page = page().with(TitleChange.Season(2))
        assertEquals(setOf(201L, 202L), page.watched())
        assertEquals(2, page.season(2).watchedEpisodes)
    }

    // MARK: - The library entry

    @Test
    fun `a status and a rating change the entry`() {
        val page = page(status = LibraryEntry.Status.WATCHING)
            .with(listOf(TitleChange.Status(LibraryEntry.Status.ON_HOLD), TitleChange.Rating(8)))
        assertEquals(LibraryEntry.Status.ON_HOLD, page.title.library?.status)
        assertEquals(8, page.title.library?.rating?.toInt())
        assertNull(page.with(TitleChange.Rating(null)).title.library?.rating)
    }

    @Test
    fun `Watched on a series ticks its episodes`() {
        val page = page(status = LibraryEntry.Status.WATCHING)
            .with(TitleChange.Status(LibraryEntry.Status.COMPLETED))
        assertEquals(setOf(101L, 102L, 103L, 201L, 202L), page.watched())
        assertNull(page.progress?.nextEpisodeId)
    }

    @Test
    fun `removed and added again, it is on its way without an entry`() {
        val removed = page(status = LibraryEntry.Status.WATCHING).with(TitleChange.Removed)
        assertNull(removed.title.library)
        assertFalse(removed.added)
        val added = removed.with(TitleChange.Added)
        assertTrue(added.added)
        assertNull(added.title.library)
        assertFalse(added.with(TitleChange.Removed).added)
    }

    @Test
    fun `an add changes nothing once the server has the entry`() {
        val before = page(status = LibraryEntry.Status.WATCHLIST)
        assertSame(before, before.with(TitleChange.Added))
    }

    // MARK: - What waits in the queue

    @Test
    fun `only the changes of this title are taken from the queue, in their order`() {
        val page = page(status = LibraryEntry.Status.WATCHING)
        val waiting = listOf(
            PendingMutation.MarkEpisodeWatched(1, episodeId = 102, titleId = TITLE, watchedAtEpochSecond = 0),
            PendingMutation.MarkEpisodeWatched(2, episodeId = 900, titleId = 8, watchedAtEpochSecond = 0),
            PendingMutation.MarkSeasonWatched(3, titleId = 8, seasonNumber = 1),
            PendingMutation.MarkWatchedUpTo(4, episodeId = 201, titleId = TITLE),
            PendingMutation.UpdateLibraryItem(5, itemId = ITEM, status = "ON_HOLD", rating = 7.0),
            PendingMutation.UpdateLibraryItem(6, itemId = 99, status = "DROPPED"),
            PendingMutation.RemoveFromLibrary(7, itemId = 99),
            PendingMutation.AddToLibrary(8, providerId = PROVIDER, titleType = "MOVIE"),
            PendingMutation.LogFilmWatched(9, titleId = 8, watchedAtEpochSecond = 0, clientRef = "r"),
        )
        assertEquals(
            listOf(
                TitleChange.Episode(102, watched = true),
                TitleChange.UpTo(201),
                TitleChange.Status(LibraryEntry.Status.ON_HOLD),
                TitleChange.Rating(7),
            ),
            page.changesIn(waiting),
        )
    }

    @Test
    fun `a removal and an add that wait are both seen`() {
        val waiting = listOf(
            PendingMutation.RemoveFromLibrary(1, itemId = ITEM),
            PendingMutation.AddToLibrary(2, providerId = PROVIDER, titleType = "TV_SERIES"),
        )
        val page = page(status = LibraryEntry.Status.WATCHING)
        assertEquals(listOf(TitleChange.Removed, TitleChange.Added), page.changesIn(waiting))
    }

    @Test
    fun `a page without its episodes takes a tick quietly`() {
        val bare = TitlePage(title(null))
        assertEquals(bare, bare.with(TitleChange.Episode(101, watched = true)))
    }

    private fun TitlePage.episode(id: Long) = seasons!!.seasons.flatMap { it.episodes }.first { it.id == id }
    private fun TitlePage.season(number: Int) = seasons!!.seasons.first { it.seasonNumber == number }
    private fun TitlePage.watched() = seasons!!.seasons.flatMap { it.episodes }.filter { it.watched }.map { it.id }.toSet()

    companion object {
        const val TITLE = 9L
        const val PROVIDER = 42L
        const val ITEM = 7L

        fun title(status: LibraryEntry.Status?) = TitleResponse(
            availability = emptyList(),
            genres = emptyList(),
            id = TITLE,
            primaryTitle = "Severance",
            providerId = PROVIDER,
            titleType = TitleResponse.TitleType.TV_SERIES,
            library = status?.let { LibraryEntry(itemId = ITEM, status = it) },
        )

        /** A special, three episodes, then two and one that has not aired. */
        private val shape = mapOf(0 to listOf(1L), 1 to listOf(101L, 102L, 103L), 2 to listOf(201L, 202L, 203L))
        private const val UNAIRED = 203L

        fun seasons(watched: Set<Long>) = SeasonsResponse(
            primaryTitle = "Severance",
            titleId = TITLE,
            seasons = shape.map { (number, ids) ->
                SeasonResponse(
                    airedEpisodes = ids.count { it != UNAIRED },
                    episodes = ids.mapIndexed { index, id ->
                        EpisodeResponse(
                            aired = id != UNAIRED,
                            code = "S0${number}E0${index + 1}",
                            episodeNumber = index + 1,
                            id = id,
                            seasonNumber = number,
                            watchCount = if (id in watched) 1 else 0,
                            watched = id in watched,
                            name = "Episode $id",
                        )
                    },
                    id = number.toLong(),
                    seasonNumber = number,
                    watchedEpisodes = ids.count { it in watched },
                )
            },
        )

        /** As the server counts it, for somebody who watched in order. */
        fun progress(watched: Set<Long>): TitleProgress {
            val run = seasons(watched).seasons.filter { it.seasonNumber > 0 }.flatMap { it.episodes }.filter { it.aired }
            val last = run.indexOfLast { it.watched }
            val next = run.drop(last + 1).firstOrNull { !it.watched }
            val count = run.count { it.watched }
            return TitleProgress(
                airedEpisodes = run.size,
                percentComplete = count * 100 / run.size,
                primaryTitle = "Severance",
                remainingMinutes = 0,
                titleId = TITLE,
                watchedEpisodes = count,
                nextEpisodeCode = next?.code,
                nextEpisodeId = next?.id,
                nextEpisodeName = next?.name,
            )
        }

        fun page(watched: Set<Long> = emptySet(), status: LibraryEntry.Status? = null) =
            TitlePage(title(status), progress(watched), seasons(watched))
    }
}
