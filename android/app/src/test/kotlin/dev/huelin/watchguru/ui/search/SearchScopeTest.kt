package dev.huelin.watchguru.ui.search

import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.ui.components.UiState
import org.junit.Assert.assertEquals
import org.junit.Test

/** All, films, series, anime in Search (#461). */
class SearchScopeTest {

    private val film = SearchHit(providerId = 1, title = "Dune", titleType = SearchHit.TitleType.MOVIE)
    private val series = SearchHit(providerId = 1, title = "Dune: Prophecy", titleType = SearchHit.TitleType.TV_SERIES)
    private val anime = series.copy(providerId = 2, title = "Frieren", anime = true)
    private val hits = listOf(film, series, anime)

    private fun narrowed(scope: SearchScope) = UiState.Content(hits).narrowedTo(scope)

    @Test
    fun `each scope keeps its own`() {
        assertEquals(UiState.Content(hits), narrowed(SearchScope.ALL))
        assertEquals(UiState.Content(listOf(film)), narrowed(SearchScope.FILMS))
        assertEquals(UiState.Content(listOf(series, anime)), narrowed(SearchScope.SERIES))
        assertEquals(UiState.Content(listOf(anime)), narrowed(SearchScope.ANIME))
    }

    @Test
    fun `nothing left is empty once the answer is there, and loading before that`() {
        val films = listOf(film)
        assertEquals(UiState.Empty, UiState.Content(films).narrowedTo(SearchScope.SERIES))
        assertEquals(UiState.Loading, UiState.Refreshing(films).narrowedTo(SearchScope.SERIES))
        assertEquals(UiState.Loading, UiState.Loading.narrowedTo(SearchScope.SERIES))
    }
}
