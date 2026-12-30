package dev.huelin.watchguru.ui.search

import androidx.annotation.StringRes
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.ui.components.UiState

/** What Search shows (#461), as iOS's scopes under the search box. */
enum class SearchScope(@param:StringRes val label: Int) {
    ALL(R.string.library_filter_all),
    FILMS(R.string.history_filter_films),
    SERIES(R.string.history_filter_series),

    /** The server's flag (#263). It also searches for anime alone. */
    ANIME(R.string.filter_anime);

    fun includes(hit: SearchHit): Boolean = when (this) {
        ALL -> true
        FILMS -> hit.titleType == SearchHit.TitleType.MOVIE
        SERIES -> hit.titleType == SearchHit.TitleType.TV_SERIES
        ANIME -> hit.anime == true
    }
}

/** A list narrowed to one scope: the results, or the week's chart. */
internal fun UiState<List<SearchHit>>.narrowedTo(scope: SearchScope): UiState<List<SearchHit>> = when {
    scope == SearchScope.ALL -> this
    this is UiState.Content -> value.filter(scope::includes).let { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
    // Still loading: no flash of an empty list.
    this is UiState.Refreshing ->
        stale.filter(scope::includes).let { if (it.isEmpty()) UiState.Loading else UiState.Refreshing(it) }
    else -> this
}
