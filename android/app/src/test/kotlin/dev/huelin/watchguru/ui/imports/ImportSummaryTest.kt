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
            row("tvtime:movie:c", titleId = 22),
        )
        // The last movie is switched off.
        val chosen = rows.dropLast(1).associate { it.sourceRef to it.titleId!! }

        assertEquals(ImportSummary(episodes = 3, shows = 2, titles = 1, watchlist = 1), importSummary(rows, chosen))
    }
}
