package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.TitleProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The title screen re-reads its library entry after a mark that can have
 * changed it (#407), and not while ticking through a series being watched.
 */
class TitleEntryReloadTest {

    private fun progress(watched: Int, next: Long?) = TitleProgress(
        airedEpisodes = 10,
        percentComplete = watched * 10,
        primaryTitle = "Severance",
        remainingMinutes = 0,
        titleId = 1,
        watchedEpisodes = watched,
        nextEpisodeId = next,
    )

    @Test
    fun `a first mark of a series not in the library reloads`() {
        assertTrue(TitleDetailViewModel.entryMayHaveMoved(null, progress(watched = 1, next = 2)))
    }

    @Test
    fun `ticking through a series being watched does not`() {
        assertFalse(TitleDetailViewModel.entryMayHaveMoved(LibraryEntry.Status.WATCHING, progress(watched = 4, next = 5)))
    }

    @Test
    fun `the last episode reloads`() {
        assertTrue(TitleDetailViewModel.entryMayHaveMoved(LibraryEntry.Status.WATCHING, progress(watched = 10, next = null)))
    }

    @Test
    fun `unticking the only episode reloads`() {
        assertTrue(TitleDetailViewModel.entryMayHaveMoved(LibraryEntry.Status.WATCHING, progress(watched = 0, next = 1)))
    }

    @Test
    fun `a mark on the Watchlist reloads`() {
        assertTrue(TitleDetailViewModel.entryMayHaveMoved(LibraryEntry.Status.WATCHLIST, progress(watched = 1, next = 2)))
    }
}
