package dev.huelin.watchguru.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.CollectionLayout
import dev.huelin.watchguru.data.LayoutStore
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: OfflineRepository,
    profileEvents: ProfileEvents,
    private val layoutStore: LayoutStore,
) : ViewModel() {

    /** Posters or rows, as last chosen on this device. */
    val layout: StateFlow<CollectionLayout?> = layoutStore.library

    fun setLayout(layout: CollectionLayout) = layoutStore.setLibrary(layout)

    private val _filter = MutableStateFlow<WatchlistControllerApi.StatusListWatchlist?>(null)
    val filter: StateFlow<WatchlistControllerApi.StatusListWatchlist?> = _filter.asStateFlow()

    private val _items = MutableStateFlow<UiState<List<WatchlistItemResponse>>>(UiState.Loading)
    val items: StateFlow<UiState<List<WatchlistItemResponse>>> = _items.asStateFlow()

    init {
        refresh()
        // The taste setup (and region changes) can add to the library from
        // outside this screen; reload rather than show the old list.
        viewModelScope.launch { profileEvents.changes.drop(1).collect { refresh() } }
        // A Plex or Trakt sync that finished moved the progress bars.
        viewModelScope.launch { profileEvents.watches.drop(1).collect { refresh() } }
    }

    fun setFilter(status: WatchlistControllerApi.StatusListWatchlist?) {
        if (_filter.value == status) return
        _filter.value = status
        refresh()
    }

    private var loading: Job? = null

    fun refresh() {
        // The newest request wins: a sync, a filter change and a return to
        // the tab can all ask at once, and the slower answer must not land
        // last (least of all one for the filter the user just left).
        loading?.cancel()
        loading = viewModelScope.launch {
            // Keep showing what is already on screen while the refresh runs.
            // Replacing a populated library with a spinner every time the user
            // returns to the tab is worse than briefly stale rows.
            val previous = _items.value.contentOrNull()
            _items.value = previous?.let { UiState.Refreshing(it) } ?: UiState.Loading

            _items.value = when (val result = repository.library(status = _filter.value)) {
                is ApiResult.Success ->
                    if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                // A failed refresh keeps the shelf that is on screen.
                is ApiResult.Failure -> previous?.let { UiState.Content(it) } ?: UiState.Error(result)
            }
        }
    }

    /**
     * Removes an item, optimistically.
     *
     * The row disappears immediately and comes back if the call fails, which is
     * what makes the undo snackbar honest: the user sees the outcome they asked
     * for, and a failure restores exactly what was there.
     */
    fun remove(item: WatchlistItemResponse) {
        val before = (_items.value as? UiState.Content)?.value ?: return
        _items.value = UiState.Content(before.filterNot { it.id == item.id })

        viewModelScope.launch {
            // Queued is a success for the purposes of the undo snackbar: the
            // row is gone locally and the removal will reach the server. Only a
            // refusal puts it back.
            if (repository.removeFromLibrary(item.id) is OfflineRepository.Written.Failed) {
                _items.value = UiState.Content(before)
            }
        }
    }
}
