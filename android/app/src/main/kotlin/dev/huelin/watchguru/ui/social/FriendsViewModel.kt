package dev.huelin.watchguru.ui.social

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The shortest query the server searches for. */
internal const val MIN_PEOPLE_QUERY = 2
private const val DEBOUNCE_MS = 300L

/**
 * The Friends tab: the caller's own profile, what the people they follow have
 * been watching, and finding other people.
 *
 * Status is re-read whenever the tab comes back into view, because the screens
 * it opens are where counts and requests change.
 */
@HiltViewModel
class FriendsViewModel @Inject constructor(
    private val social: SocialRepository,
) : ViewModel() {

    private val _status = MutableStateFlow<UiState<SocialStatusResponse>>(UiState.Loading)
    val status: StateFlow<UiState<SocialStatusResponse>> = _status.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /** [UiState.Empty] while the box holds too little to search for. */
    private val _results = MutableStateFlow<UiState<List<SocialUserResponse>>>(UiState.Empty)
    val results: StateFlow<UiState<List<SocialUserResponse>>> = _results.asStateFlow()

    /** What people the caller follows have watched; loaded with the status, a page at a time after. */
    private val _feed = MutableStateFlow<UiState<List<FeedItemResponse>>>(UiState.Loading)
    val feed: StateFlow<UiState<List<FeedItemResponse>>> = _feed.asStateFlow()
    private var feedNext: String? = null
    private var feedLoadingMore = false

    private val _leaving = MutableStateFlow(false)
    val leaving: StateFlow<Boolean> = _leaving.asStateFlow()

    /** A failed leave, reported once as a snackbar. */
    private val _actionFailure = MutableStateFlow<ApiResult.Failure?>(null)
    val actionFailure: StateFlow<ApiResult.Failure?> = _actionFailure.asStateFlow()

    init {
        load()
        observeQuery()
    }

    fun load() {
        viewModelScope.launch {
            val current = _status.value
            if (current is UiState.Content) _status.value = UiState.Refreshing(current.value)
            _status.value = when (val result = social.status()) {
                is ApiResult.Success -> UiState.Content(result.value)
                // Keep what is on screen when a background refresh fails.
                is ApiResult.Failure -> if (current is UiState.Content) current else UiState.Error(result)
            }
            val own = _status.value.contentOrNull()?.profile
            if (own != null && !own.hidden && own.guidelinesAccepted) loadFeed()
        }
    }

    private suspend fun loadFeed() {
        val shown = _feed.value
        when (val result = social.feed(null)) {
            is ApiResult.Success -> {
                feedNext = result.value.next
                _feed.value = if (result.value.items.isEmpty()) UiState.Empty else UiState.Content(result.value.items)
            }
            // A refresh that fails keeps the entries already shown.
            is ApiResult.Failure -> if (shown !is UiState.Content) _feed.value = UiState.Error(result)
        }
    }

    /** Called as the last entries come into view. */
    fun loadMoreFeed() {
        val shown = (_feed.value as? UiState.Content)?.value ?: return
        val cursor = feedNext ?: return
        if (feedLoadingMore) return
        feedLoadingMore = true
        viewModelScope.launch {
            val result = social.feed(cursor)
            if (result is ApiResult.Success) {
                feedNext = result.value.next
                _feed.value = UiState.Content(shown + result.value.items)
            }
            feedLoadingMore = false
        }
    }

    fun retryFeed() {
        _feed.value = UiState.Loading
        viewModelScope.launch { loadFeed() }
    }

    fun setQuery(value: String) {
        _query.value = value
    }

    @OptIn(FlowPreview::class)
    private fun observeQuery() {
        viewModelScope.launch {
            _query
                .map { it.trim().removePrefix("@") }
                .distinctUntilChanged()
                .debounce(DEBOUNCE_MS)
                .collectLatest { query -> search(query) }
        }
    }

    private suspend fun search(query: String) {
        if (query.length < MIN_PEOPLE_QUERY) {
            _results.value = UiState.Empty
            return
        }
        _results.value = UiState.Loading
        _results.value = when (val result = social.search(query)) {
            is ApiResult.Success -> UiState.Content(result.value)
            is ApiResult.Failure -> UiState.Error(result)
        }
    }

    /** Re-runs the current search, for its Retry. */
    fun retrySearch() {
        viewModelScope.launch { search(_query.value.trim().removePrefix("@")) }
    }

    fun leave() {
        viewModelScope.launch {
            _leaving.value = true
            when (val result = social.leave()) {
                is ApiResult.Success -> {
                    _query.value = ""
                    load()
                }
                is ApiResult.Failure -> _actionFailure.value = result
            }
            _leaving.value = false
        }
    }

    fun dismissFailure() {
        _actionFailure.value = null
    }
}
