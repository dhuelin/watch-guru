package dev.huelin.watchguru.ui.social

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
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
    private val catalog: WatchGuruRepository,
    private val offline: OfflineRepository,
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
    /** Pages of the feed on screen. */
    private var feedPages = 0
    /** Bumped by every fresh load, so a page that arrives after one is dropped rather than appended. */
    private var feedGeneration = 0

    /** Whether there is more feed below, and whether fetching it is under way or failed. */
    private val _feedMore = MutableStateFlow(ListEnd.COMPLETE)
    val feedMore: StateFlow<ListEnd> = _feedMore.asStateFlow()

    /** The first page is on its way again: the next one is asked for after it. */
    private val _feedReloading = MutableStateFlow(false)
    val feedReloading: StateFlow<Boolean> = _feedReloading.asStateFlow()

    /** The newest recommendation not yet looked at, shown as a card in the feed. */
    private val _newestRecommendation = MutableStateFlow<RecommendationResponse?>(null)
    val newestRecommendation: StateFlow<RecommendationResponse?> = _newestRecommendation.asStateFlow()

    /** "Add to Watchlist" taps on feed cards, by title. */
    private val _wanted = MutableStateFlow<Map<Long, WantState>>(emptyMap())
    val wanted: StateFlow<Map<Long, WantState>> = _wanted.asStateFlow()

    /**
     * Loads under way, counted: a pull's indicator stays until the status,
     * the feed and the newest recommendation have all come back (#334), as
     * on iOS, and an overlapping quiet reload keeps it until that one ends.
     */
    private val _loads = MutableStateFlow(0)
    val loadsInFlight: StateFlow<Int> = _loads.asStateFlow()

    private val _leaving = MutableStateFlow(false)
    val leaving: StateFlow<Boolean> = _leaving.asStateFlow()

    /** Likes as tapped, by feed entry, ahead of the feed itself. */
    private val _likes = MutableStateFlow<Map<Long, Likes>>(emptyMap())
    val likes: StateFlow<Map<Long, Likes>> = _likes.asStateFlow()

    /** Entries with a like on its way; a tap meanwhile is sent after it. */
    private val likesSending = mutableSetOf<Long>()

    /** A failed leave, reported once as a snackbar. */
    private val _actionFailure = MutableStateFlow<ApiResult.Failure?>(null)
    val actionFailure: StateFlow<ApiResult.Failure?> = _actionFailure.asStateFlow()

    init {
        load()
        observeQuery()
        // Somebody just blocked leaves the feed and the results.
        viewModelScope.launch { social.peopleChanges.drop(1).collect { load() } }
    }

    fun load() = reload(returning = false)

    /**
     * Back on screen. Somebody who read past the first page keeps their place:
     * a fresh first page would take the rows away under them. A pull starts over.
     */
    fun returned() = reload(returning = true)

    private fun reload(returning: Boolean) {
        // A title added here may have been removed elsewhere since.
        _wanted.update { wanted -> wanted.filterValues { it == WantState.ADDING } }
        _loads.update { it + 1 }
        // Starting over is still owed if this load fails: the next return does it.
        if (!returning) feedPages = 0
        viewModelScope.launch {
            try {
                _status.value.contentOrNull()?.let { _status.value = UiState.Refreshing(it) }
                _status.value = when (val result = social.status()) {
                    is ApiResult.Success -> UiState.Content(result.value)
                    // Keep what is on screen when a background refresh fails,
                    // also when another load is still under way.
                    is ApiResult.Failure ->
                        _status.value.contentOrNull()?.let { UiState.Content(it) } ?: UiState.Error(result)
                }
                val own = _status.value.contentOrNull()?.profile
                // Left Friends: a profile made later starts with a fresh feed.
                if (own == null) feedPages = 0
                if (own != null && !own.hidden && own.guidelinesAccepted) {
                    val keepFeed = returning && (feedPages > 1 || _feedMore.value == ListEnd.LOADING)
                    if (!keepFeed) loadFeed()
                    loadNewestRecommendation(own.unseenRecommendations)
                }
            } finally {
                _loads.update { it - 1 }
            }
        }
    }

    /**
     * Only asked for when there is something unseen: the count is already on
     * the status, so a user with nothing new costs no request.
     */
    private suspend fun loadNewestRecommendation(unseen: Int) {
        if (unseen <= 0) {
            _newestRecommendation.value = null
            return
        }
        val result = social.recommendations(0)
        if (result is ApiResult.Success) _newestRecommendation.value = result.value.firstOrNull { !it.seen }
    }

    /**
     * Adds a title from the feed to the watchlist.
     *
     * The feed knows the title but not the caller's library, so the title is
     * read first: one already in the library is left as it is, whatever its
     * status, rather than moved back to the watchlist.
     */
    fun wantToWatch(titleId: Long) {
        if (_wanted.value[titleId] != null) return
        _wanted.update { it + (titleId to WantState.ADDING) }
        viewModelScope.launch {
            val outcome = when (val title = catalog.title(titleId)) {
                is ApiResult.Failure -> title
                is ApiResult.Success -> if (title.value.library != null) {
                    WantState.ALREADY_IN_LIBRARY
                } else {
                    // Through the offline layer like every other add, so it is
                    // counted, refreshes the widget, and survives a dropped
                    // network. Queued counts as added: it will be sent.
                    val written = offline.addToLibrary(
                        AddToWatchlist(
                            providerId = title.value.providerId,
                            titleType = AddToWatchlist.TitleType.valueOf(title.value.titleType.value),
                            status = AddToWatchlist.Status.WATCHLIST,
                        ),
                        UsageEvent.AddSource.FRIEND,
                    )
                    if (written is OfflineRepository.Written.Failed) written.failure else WantState.ADDED
                }
            }
            when (outcome) {
                is WantState -> _wanted.update { it + (titleId to outcome) }
                is ApiResult.Failure -> {
                    _wanted.update { it - titleId }
                    _actionFailure.value = outcome
                }
            }
        }
    }

    /**
     * Flips the heart at once and sends it. Taps while one is on its way are
     * not lost: the sender keeps going until the server agrees with what is
     * shown.
     */
    fun toggleLike(item: FeedItemResponse) {
        val shown = _likes.value[item.id] ?: Likes(item.likes, item.liked)
        _likes.update { it + (item.id to Likes(maxOf(0, shown.count + if (shown.liked) -1 else 1), !shown.liked)) }
        if (!likesSending.add(item.id)) return
        viewModelScope.launch {
            try {
                while (true) {
                    val wanted = _likes.value[item.id]?.liked ?: return@launch
                    val result = social.setLiked(item.id, wanted)
                    // Tapped again meanwhile: send that too.
                    if (_likes.value[item.id]?.liked != wanted) continue
                    when (result) {
                        is ApiResult.Success -> _likes.update {
                            it + (item.id to Likes(result.value.likes, result.value.liked))
                        }
                        is ApiResult.Failure -> {
                            _likes.update { likes ->
                                val now = likes[item.id] ?: return@update likes
                                likes + (item.id to Likes(maxOf(0, now.count + if (wanted) -1 else 1), !wanted))
                            }
                            _actionFailure.value = result
                        }
                    }
                    return@launch
                }
            } finally {
                likesSending.remove(item.id)
            }
        }
    }

    private suspend fun loadFeed() {
        val generation = ++feedGeneration
        val shown = _feed.value
        val likesBefore = _likes.value
        val sendingBefore = likesSending.toSet()
        _feedReloading.value = true
        val result = social.feed(null)
        if (generation != feedGeneration) return
        _feedReloading.value = false
        when (result) {
            is ApiResult.Success -> {
                feedNext = result.value.next
                feedPages = 1
                _feedMore.value = if (feedNext == null) ListEnd.COMPLETE else ListEnd.MORE
                // The fresh page knows the likes that were settled before it
                // was asked for; any tap since, or still on its way, stays ahead.
                _likes.update { likes ->
                    likes.filter { (id, now) -> id in sendingBefore || id in likesSending || likesBefore[id] != now }
                }
                _feed.value = if (result.value.items.isEmpty()) UiState.Empty else UiState.Content(result.value.items)
            }
            // A refresh that fails keeps the entries already shown, and frees
            // the foot of the list from a page it dropped.
            is ApiResult.Failure -> if (shown !is UiState.Content) {
                _feed.value = UiState.Error(result)
            } else {
                _feedMore.value = _feedMore.value.afterFailedReload()
            }
        }
    }

    /** The button under a page that failed. */
    fun retryMoreFeed() {
        if (_feedMore.value == ListEnd.FAILED) _feedMore.value = ListEnd.MORE
        loadMoreFeed()
    }

    /** Called as the last entries come into view. */
    fun loadMoreFeed() {
        if (_feed.value !is UiState.Content) return
        val cursor = feedNext ?: return
        if (_feedMore.value != ListEnd.MORE || _feedReloading.value) return
        val generation = feedGeneration
        _feedMore.value = ListEnd.LOADING
        viewModelScope.launch {
            val result = social.feed(cursor)
            // A refresh started meanwhile owns the list now.
            if (generation != feedGeneration) return@launch
            val shown = (_feed.value as? UiState.Content)?.value
            if (result is ApiResult.Success && shown != null) {
                feedNext = result.value.next
                feedPages++
                _feed.value = UiState.Content(shown + result.value.items)
                _feedMore.value = if (feedNext == null) ListEnd.COMPLETE else ListEnd.MORE
            } else {
                _feedMore.value = ListEnd.FAILED
            }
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

    /** Re-runs the current search, for its Retry and a pull while searching. */
    fun retrySearch() {
        _loads.update { it + 1 }
        viewModelScope.launch {
            try {
                search(_query.value.trim().removePrefix("@"))
            } finally {
                _loads.update { it - 1 }
            }
        }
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

/** Where a feed card's "Add to Watchlist" stands. */
enum class WantState { ADDING, ADDED, ALREADY_IN_LIBRARY }

/** Likes on a feed entry as shown: how many, and whether the user is one of them. */
data class Likes(val count: Int, val liked: Boolean)
