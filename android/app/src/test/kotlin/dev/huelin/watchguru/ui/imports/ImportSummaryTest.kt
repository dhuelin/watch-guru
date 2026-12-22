package dev.huelin.watchguru.ui.imports

import dev.huelin.watchguru.api.models.ImportRowResponse
import org.junit.Assert.assertEquals
import org.junit.Test

class ImportSummaryTest {

    private fun row(ref: String, titleId: Long, episodeId: Long? = null) = ImportRowResponse(
        candidates = emptyList(),
        sourceRef = ref,
        status = ImportRowResponse.Status.MATCHED,
        titleText = "x",
        episodeId = episodeId,
        titleId = titleId,
    )

    @Test
    fun countsEpisodesShowsTitlesAndWatchlistOfSelectedRowsOnly() {
        val rows = listOf(
            row("tvtime:episode:1", titleId = 10, episodeId = 100),
            row("tvtime:episode:2", titleId = 10, episodeId = 101),
            row("tvtime:episode:3", titleId = 11, episodeId = 102),
            row("tvtime:movie:a", titleId = 20),
            row("watchlist:tvtime:movie:b", titleId = 21),
            row("list:Best%20of%3A%202024:letterboxd:x", titleId = 23),
            row("tvtime:movie:c", titleId = 22),
        )
        // The last movie is switched off.
        val chosen = rows.dropLast(1).associate { it.sourceRef to it.titleId!! }

        assertEquals(ImportSummary(episodes = 3, shows = 2, titles = 1, watchlist = 1, lists = 1), importSummary(rows, chosen))
    }

    @Test
    fun readsTheListNameFromTheReference() {
        assertEquals("Best of: 2024 + more", importListName("list:Best%20of%3A%202024%20%2B%20more:imdb:tt1"))
        assertEquals(null, importListName("watchlist:imdb:tt1"))
        assertEquals(null, importListName("list:broken"))
    }
}
