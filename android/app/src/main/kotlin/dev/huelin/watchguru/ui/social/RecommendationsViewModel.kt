package dev.huelin.watchguru.ui.social

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.api.models.ReportReason
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.UiState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private const val PAGE_SIZE = 50

/**
 * What people have recommended to the caller. Opening the list counts as
 * having seen them all, which clears the badge on the Friends tab.
 */
@HiltViewModel
class RecommendationsViewModel @Inject constructor(
    private val social: SocialRepository,
    private val offline: OfflineRepository,
    private val profileEvents: ProfileEvents,
) : ViewModel() {

    /**
     * Titles added from this list, by title id, so every recommendation of
     * the same title shows it at once without reading the list again.
     */
    private val _wanted = MutableStateFlow<Map<Long, WantState>>(emptyMap())
    val wanted: StateFlow<Map<Long, WantState>> = _wanted.asStateFlow()

    private val _items = MutableStateFlow<UiState<List<RecommendationResponse>>>(UiState.Loading)
    val items: StateFlow<UiState<List<RecommendationResponse>>> = _items.asStateFlow()

    /** A failed dismiss or report, reported once. */
    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /** A report that went through, confirmed once. */
    private val _reported = MutableStateFlow(false)
    val reported: StateFlow<Boolean> = _reported.asStateFlow()

    private val _end = MutableStateFlow(ListEnd.COMPLETE)

    /** What the foot of the list shows: nothing, a spinner or a retry. */
    val end: StateFlow<ListEnd> = _end.asStateFlow()

    private var nextPage = 0

    /**
     * A reload in flight with the rows still on screen (#343). A flag beside
     * Content rather than UiState.Refreshing, so dismissing, accepting and
     * adding stay usable while it runs.
     */
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** Answers from a load or page that a newer load replaced are dropped. */
    private var generation = 0

    init {
        load()
    }

    /**
     * The first page again. Rows already on screen stay while it loads (a
     * pull to refresh), and stay if it fails; a first load shows the error.
     */
    fun load() {
        val gen = ++generation
        if (_items.value is UiState.Content) _refreshing.value = true else _items.value = UiState.Loading
        viewModelScope.launch {
            val result = social.recommendations(0)
            if (gen != generation) return@launch
            _refreshing.value = false
            when (result) {
                is ApiResult.Success -> {
                    nextPage = 1
                    _end.value = ListEnd.after(result.value.size, full = PAGE_SIZE)
                    _items.value = if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                }
                is ApiResult.Failure -> {
                    _end.value = _end.value.afterFailedReload()
                    if (_items.value !is UiState.Content) _items.value = UiState.Error(result)
                }
            }
            // Finished even if the screen is left at once, so the badge the
            // Friends tab reads on coming back is already cleared.
            (_items.value as? UiState.Content)?.value?.firstOrNull()?.let { newest ->
                withContext(NonCancellable) { social.recommendationsSeen(newest.id) }
            }
        }
    }

    fun loadMore() {
        if (_items.value !is UiState.Content) return
        // Not while the first page loads again: its answer resets the paging.
        if (_end.value != ListEnd.MORE || _refreshing.value) return
        _end.value = ListEnd.LOADING
        val gen = generation
        viewModelScope.launch {
            val result = social.recommendations(nextPage)
            if (gen != generation) return@launch
            if (result is ApiResult.Success) {
                nextPage++
                _end.value = ListEnd.after(result.value.size, full = PAGE_SIZE)
                // The rows as they are now: one dismissed meanwhile stays away.
                val shown = (_items.value as? UiState.Content)?.value.orEmpty()
                val rows = shown + result.value.filter { new -> shown.none { it.id == new.id } }
                _items.value = if (rows.isEmpty()) UiState.Empty else UiState.Content(rows)
            } else {
                _end.value = ListEnd.FAILED
            }
        }
    }

    /** The button under a page that failed. */
    fun retryMore() {
        if (_end.value == ListEnd.FAILED) _end.value = ListEnd.MORE
        loadMore()
    }

    /** Removes it at once; puts it back if the server says no. */
    fun dismiss(item: RecommendationResponse) {
        remove(item) { social.dismissRecommendation(item.id) }
    }

    fun report(item: RecommendationResponse, reason: ReportReason, note: String?) {
        remove(item) {
            social.reportRecommendation(item.id, reason, note).also {
                if (it is ApiResult.Success) _reported.value = true
            }
        }
    }

    private fun remove(item: RecommendationResponse, action: suspend () -> ApiResult<Unit>) {
        val before = (_items.value as? UiState.Content)?.value ?: return
        val after = before.filter { it.id != item.id }
        _items.value = if (after.isEmpty()) UiState.Empty else UiState.Content(after)
        viewModelScope.launch {
            val result = action()
            if (result is ApiResult.Failure) {
                // Back where it was, keeping anything loaded meanwhile.
                val now = (_items.value as? UiState.Content)?.value.orEmpty()
                if (now.none { it.id == item.id }) {
                    val at = before.indexOf(item).coerceIn(0, now.size)
                    _items.value = UiState.Content(now.toMutableList().apply { add(at, item) })
                }
                _failure.value = result
            }
        }
    }

    /**
     * Onto the watchlist, through the offline layer like every other add.
     * The recommendation stays: adding it is not dismissing it.
     */
    fun addToWatchlist(item: RecommendationResponse) {
        val providerId = item.providerId ?: return
        if (item.titleId in _wanted.value) return
        _wanted.update { it + (item.titleId to WantState.ADDING) }
        viewModelScope.launch {
            val written = offline.addToLibrary(
                AddToWatchlist(
                    providerId = providerId,
                    titleType = AddToWatchlist.TitleType.valueOf(item.titleType.value),
                    status = AddToWatchlist.Status.WATCHLIST,
                ),
                UsageEvent.AddSource.RECOMMENDATION,
            )
            if (written is OfflineRepository.Written.Failed) {
                _wanted.update { it - item.titleId }
                _failure.value = written.failure
            } else {
                _wanted.update { it + (item.titleId to WantState.ADDED) }
                profileEvents.watchesChanged()
            }
        }
    }

    fun dismissFailure() {
        _failure.value = null
    }

    fun dismissReported() {
        _reported.value = false
    }
}

/**
 * What a recommendation offers about the library: nothing when an older
 * server sent neither field, else add, adding, or already there.
 */
internal fun libraryState(item: RecommendationResponse, wanted: WantState?): WantState? = when {
    wanted != null -> wanted
    item.inLibrary == true -> WantState.ALREADY_IN_LIBRARY
    else -> null
}

/** Whether the add button can be offered at all. */
internal fun canAdd(item: RecommendationResponse): Boolean = item.inLibrary == false && item.providerId != null
