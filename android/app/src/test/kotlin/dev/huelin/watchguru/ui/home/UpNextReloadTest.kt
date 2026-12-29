package dev.huelin.watchguru.ui.home

import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.ui.components.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What stays on Up Next while it is read again (#416). */
class UpNextReloadTest {

    private val cards = listOf(
        UpNextResponse(
            airedEpisodes = 10, nextEpisodeCode = "S01E02", nextEpisodeId = 2,
            primaryTitle = "Severance", titleId = 1, watchedEpisodes = 1,
        ),
    )

    @Test
    fun `cards stay, whoever asks`() {
        assertEquals(cards, HomeViewModel.kept(UiState.Content(cards), quiet = true))
        assertEquals(cards, HomeViewModel.kept(UiState.Refreshing(cards), quiet = false))
    }

    @Test
    fun `the empty screen stays in a quiet refresh, and in the next one before it has ended`() {
        assertEquals(emptyList<UpNextResponse>(), HomeViewModel.kept(UiState.Empty, quiet = true))
        assertEquals(emptyList<UpNextResponse>(), HomeViewModel.kept(UiState.Refreshing(emptyList()), quiet = true))
    }

    @Test
    fun `after the taste setup it is not said to be empty before it is known`() {
        assertNull(HomeViewModel.kept(UiState.Empty, quiet = false))
        assertNull(HomeViewModel.kept(UiState.Refreshing(emptyList()), quiet = false))
    }

    @Test
    fun `a first load and an error page have nothing to keep`() {
        assertNull(HomeViewModel.kept(UiState.Loading, quiet = true))
        assertNull(HomeViewModel.kept(UiState.Error(ApiResult.Failure.Offline), quiet = true))
    }
}
