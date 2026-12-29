package dev.huelin.watchguru.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/**
 * What an empty Up Next offers to start (#416): the series on the Watchlist.
 *
 * Apart from [HomeViewModel], so that it is only asked for while Up Next has
 * nothing to show.
 */
@HiltViewModel
class StartWatchingViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    profileEvents: ProfileEvents,
) : ViewModel() {

    /** Null until the first answer, so that the screen settles once. */
    private val _series = MutableStateFlow<List<TitleResponse>?>(null)
    val series: StateFlow<List<TitleResponse>?> = _series.asStateFlow()

    private var loading: Job? = null

    init {
        // The taste setup has just filled the Watchlist: what was offered
        // before it is not the answer any more, and would show for a moment
        // as "nothing". Up Next reads itself again and then asks here.
        viewModelScope.launch {
            profileEvents.changes.drop(1).collect {
                loading?.cancel()
                _series.value = null
            }
        }
    }

    fun load() {
        loading?.cancel()
        loading = viewModelScope.launch {
            val result = repository.library(
                status = WatchlistControllerApi.StatusListWatchlist.WATCHLIST,
                size = PAGE,
            )
            _series.value = when (result) {
                is ApiResult.Success -> result.value.map { it.title }
                    // Up Next is series only: a film has no next episode. And
                    // only what has begun.
                    .filter { it.titleType == TitleResponse.TitleType.TV_SERIES }
                    .filter { it.releaseDate?.isAfter(LocalDate.now()) != true }
                    .take(SHOWN)
                // An offer, not the screen's content: without it the message
                // and its buttons still stand.
                is ApiResult.Failure -> _series.value.orEmpty()
            }
        }
    }

    private companion object {
        /** One page, the newest first: enough to find some series among the films. */
        const val PAGE = 50
        const val SHOWN = 10
    }
}
