package dev.huelin.watchguru.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.CollectionLayout
import dev.huelin.watchguru.data.LayoutStore
import dev.huelin.watchguru.data.LibrarySort
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.retryingFirstLoad
import dev.huelin.watchguru.data.withKeptCopyMeanwhile
import dev.huelin.watchguru.ui.components.QuickStatus
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.WatchedQuestion
import dev.huelin.watchguru.ui.components.contentOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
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

    /** The order of the titles, kept on this device like the layout. */
    val sort: StateFlow<LibrarySort> = layoutStore.librarySort

    fun setSort(sort: LibrarySort) = layoutStore.setLibrarySort(sort)

    /** The search box's text, or null while it is closed (#461). Narrows what is loaded. */
    private val _query = MutableStateFlow<String?>(null)
    val query: StateFlow<String?> = _query.asStateFlow()

    fun search(query: String?) {
        if (_query.value == query) return
        _query.value = query
        // As with a filter: ticked titles may be hidden now.
        _selection.value = null
    }

    private val _filter = MutableStateFlow<WatchlistControllerApi.StatusListWatchlist?>(null)
    val filter: StateFlow<WatchlistControllerApi.StatusListWatchlist?> = _filter.asStateFlow()

    /**
     * The Anime filter (#263), on top of the status one: narrows what is
     * loaded, so it costs no request.
     */
    private val _animeOnly = MutableStateFlow(false)
    val animeOnly: StateFlow<Boolean> = _animeOnly.asStateFlow()

    fun setAnimeOnly(on: Boolean) {
        if (_animeOnly.value == on) return
        _animeOnly.value = on
        // As with a status filter: ticked titles may be hidden now.
        _selection.value = null
    }

    private val _items = MutableStateFlow<UiState<List<WatchlistItemResponse>>>(UiState.Loading)
    val items: StateFlow<UiState<List<WatchlistItemResponse>>> = _items.asStateFlow()

    // Before init, whose first refresh sets them: declared below it, their
    // initialisers would run afterwards and forget the first load's job.
    private var loading: Job? = null

    /** The filter the titles on screen were loaded for (#345). */
    private var shownFilter: WatchlistControllerApi.StatusListWatchlist? = null

    /**
     * The titles on screen are the copy from last time, shown while a load is
     * slow or for want of a connection, and no answer has replaced them yet
     * (#439).
     */
    private var keptCopy = false

    /** Changes made here and still being sent. */
    private var changesUnderWay = 0

    init {
        refresh()
        // The taste setup (and region changes) can add to the library from
        // outside this screen; reload rather than show the old list.
        viewModelScope.launch { profileEvents.changes.drop(1).collect { refresh() } }
        // A Plex or Trakt sync that finished, or episodes marked on a title
        // screen, moved the progress bars. After a quiet moment, and once:
        // someone ticking through a season sends one of these per episode,
        // and each reload reads the whole library.
        viewModelScope.launch {
            profileEvents.watches.drop(1).collectLatest {
                delay(WATCHES_QUIET_MILLIS)
                refresh()
            }
        }
    }

    fun setFilter(status: WatchlistControllerApi.StatusListWatchlist?) {
        if (_filter.value == status) return
        _filter.value = status
        // A new filter hides ticked titles; a new filter starts afresh.
        _selection.value = null
        refresh()
    }

    /** Back on the screen: what was only known from last time is asked again. */
    fun returned() {
        if (needsAnswer() && loading?.isActive != true) refresh()
    }

    fun refresh() {
        // The newest request wins: a sync, a filter change and a return to
        // the tab can all ask at once, and the slower answer must not land
        // last (least of all one for the filter the user just left).
        loading?.cancel()
        loading = viewModelScope.launch {
            // Keep showing what is already on screen while the refresh runs.
            // Replacing a populated library with a spinner every time the user
            // returns to the tab is worse than briefly stale rows.
            val filter = _filter.value
            // Only titles of this filter: a new filter shows the placeholder
            // rather than the previous filter's titles under its chip (#345).
            val previous = _items.value.contentOrNull().takeIf { shownFilter == filter }
            _items.value = previous?.let { UiState.Refreshing(it) } ?: UiState.Loading
            if (previous == null) keptCopy = false

            // A first load is retried quietly before it shows an error (#298).
            val result = if (previous == null) {
                withKeptCopyMeanwhile(
                    // Only the whole library is kept, not one status of it.
                    kept = { if (filter == null) repository.keptLibrary()?.takeIf { it.isNotEmpty() } else null },
                    show = {
                        shownFilter = filter
                        keptCopy = true
                        _items.value = UiState.Refreshing(it)
                    },
                ) { retryingFirstLoad { repository.libraryRead(status = filter) } }
            } else {
                repository.libraryRead(status = filter)
            }
            _items.value = when (result) {
                is ApiResult.Success -> {
                    shownFilter = filter
                    keptCopy = result.value.keptCopy
                    result.value.items.let { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
                }
                is ApiResult.Failure -> afterFailure(
                    // Or the copy that came up while a first load was slow.
                    previous ?: _items.value.contentOrNull(),
                    sameFilter = shownFilter == filter,
                    result,
                )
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
        val before = _items.value.contentOrNull() ?: return
        // A reload still reading pages would put the row back when it lands:
        // it asked before this removal. Cut short, it keeps the rows as they
        // are now.
        loading?.cancel()
        _items.value = UiState.Content(before.filterNot { it.id == item.id })
        changesUnderWay += 1

        viewModelScope.launch {
            // Queued is a success for the purposes of the undo snackbar: the
            // row is gone locally and the removal will reach the server. Only a
            // refusal puts it back.
            val written = repository.removeFromLibrary(
                item.id,
                UsageEvent.MediaType.of(item.title.titleType.value),
                wasOnWatchlist = item.status == WatchlistItemResponse.Status.WATCHLIST,
            )
            if (written is OfflineRepository.Written.Failed) {
                _items.value = UiState.Content(before)
                _actionFailure.value = written.failure
            }
            changesUnderWay -= 1
            if (needsAnswer()) refresh()
        }
    }

    /**
     * Whether the load dropped for a change was the first answer: the titles
     * are from last time then, perhaps from days ago, and would stay. Asked
     * after the last change, which the answer then has in it.
     */
    private fun needsAnswer(): Boolean = keptCopy && changesUnderWay == 0

    /**
     * The library items ticked for a quick status (#159), or null when not
     * selecting. Held here rather than in the screen so a rotation keeps it.
     */
    private val _selection = MutableStateFlow<Set<Long>?>(null)

    /**
     * A removal or status change the server refused (#367). The rows go
     * back, so this is what tells the user to try again; once per batch.
     */
    private val _actionFailure = MutableStateFlow<ApiResult.Failure?>(null)
    val actionFailure: StateFlow<ApiResult.Failure?> = _actionFailure.asStateFlow()

    fun dismissActionFailure() {
        _actionFailure.value = null
    }
    val selection: StateFlow<Set<Long>?> = _selection.asStateFlow()

    /** A long press: start selecting, with that title ticked. */
    fun startSelection(itemId: Long) {
        _selection.value = setOf(itemId)
    }

    /** A tap while selecting. Unticking the last one leaves selection, as Photos does. */
    fun toggleSelection(itemId: Long) {
        val current = _selection.value ?: return
        _selection.value = (if (itemId in current) current - itemId else current + itemId).ifEmpty { null }
    }

    fun clearSelection() {
        _selection.value = null
    }

    /** The question before the ticked titles are set to Watched (#415). */
    private val _question = MutableStateFlow<WatchedQuestion?>(null)
    val question: StateFlow<WatchedQuestion?> = _question.asStateFlow()

    fun dismissQuestion() {
        _question.value = null
    }

    /** One of the bar's buttons: asks first where a series would lose its place. */
    fun chose(status: QuickStatus) {
        val ids = _selection.value ?: return
        val question = if (status == QuickStatus.WATCHED) {
            WatchedQuestion.of(_items.value.contentOrNull().orEmpty().filter { it.id in ids })
        } else {
            null
        }
        if (question == null) applyToSelection(status) else _question.value = question
    }

    /**
     * Gives every ticked title one of the quick statuses, optimistically.
     *
     * The rows change at once, and one the filter no longer covers leaves the
     * list. Sent one by one through the queue, so a selection made offline
     * still lands; a refusal from the server reloads, so the screen shows
     * what was actually kept.
     */
    fun applyToSelection(status: QuickStatus) {
        val ids = _selection.value ?: return
        _selection.value = null
        val before = _items.value.contentOrNull() ?: return
        val changing = before.filter { it.id in ids && it.status != status.status }
        if (changing.isEmpty()) return

        val filter = _filter.value
        val after = before.mapNotNull { item ->
            when {
                item.id !in ids -> item
                filter != null && filter.value != status.status.value -> null
                else -> item.copy(status = status.status)
            }
        }
        // As in remove: a reload in flight asked before this change.
        loading?.cancel()
        _items.value = if (after.isEmpty()) UiState.Empty else UiState.Content(after)
        changesUnderWay += 1

        viewModelScope.launch {
            val update = UpdateWatchlistItem(status = UpdateWatchlistItem.Status.valueOf(status.status.name))
            var refused = false
            for (item in changing) {
                val written = repository.updateLibraryItem(
                    item.id, update, UsageEvent.MediaType.of(item.title.titleType.value), UsageEvent.AddSource.LIBRARY,
                )
                if (written is OfflineRepository.Written.Failed) {
                    if (!refused) _actionFailure.value = written.failure
                    refused = true
                }
            }
            changesUnderWay -= 1
            if (refused || needsAnswer()) refresh()
        }
    }

    internal companion object {
        /**
         * What a failed load leaves on screen. A quiet reload of the same
         * filter keeps the titles already shown; a new filter must not show
         * the previous filter's titles under its chip, so it shows the error.
         */
        fun <T> afterFailure(previous: T?, sameFilter: Boolean, failure: ApiResult.Failure): UiState<T> =
            if (previous != null && sameFilter) UiState.Content(previous) else UiState.Error(failure)
    }
}

/** How long watch history must stay unchanged before the Library reloads for it. */
private const val WATCHES_QUIET_MILLIS = 1_500L
