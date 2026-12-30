package dev.huelin.watchguru.ui.search

import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.analytics.Analytics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.CollectionLayout
import dev.huelin.watchguru.data.LayoutStore
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.RecentSearches
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.components.QuickStatus
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.WatchedQuestion
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.navigation.TitleId
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The minimum the backend will act on; shorter queries come back empty. */
private const val MIN_QUERY_LENGTH = 2
private const val DEBOUNCE_MS = 300L

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    private val offline: OfflineRepository,
    private val layoutStore: LayoutStore,
    private val recentSearches: RecentSearches,
    private val analytics: Analytics,
) : ViewModel() {

    /** Offered while the box is empty (#461). */
    val recents: StateFlow<List<String>> = recentSearches.searches

    /** A search that was meant: sent off, or one of its results used. */
    fun rememberSearch() = recentSearches.add(_query.value)

    fun clearRecents() = recentSearches.clear()

    /**
     * Posters or rows, as last chosen on this device. Null until one is
     * chosen: trending is then a shelf and results are rows.
     */
    val layout: StateFlow<CollectionLayout?> = layoutStore.search

    fun setLayout(layout: CollectionLayout) = layoutStore.setSearch(layout)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _results = MutableStateFlow<UiState<List<SearchHit>>>(UiState.Empty)
    val results: StateFlow<UiState<List<SearchHit>>> = _results.asStateFlow()

    /**
     * The question [results] answers, which is not yet the text in the box
     * while somebody types; "" for none. Set in one step with them.
     */
    private val _answered = MutableStateFlow("")
    val answered: StateFlow<String> = _answered.asStateFlow()

    /**
     * What people are watching this week, shown while the box is empty.
     *
     * Held apart from [results] rather than loaded into it: coming back to an
     * empty box should not cost a request, and a search that found nothing must
     * still read as "nothing found" rather than silently becoming a chart.
     */
    private val _trending = MutableStateFlow<UiState<List<SearchHit>>>(UiState.Loading)
    val trending: StateFlow<UiState<List<SearchHit>>> = _trending.asStateFlow()

    /** All, films, series, or anime (#263): what the results and the chart are narrowed to. */
    private val _scope = MutableStateFlow(SearchScope.ALL)
    val scope: StateFlow<SearchScope> = _scope.asStateFlow()
    private val animeOnly get() = _scope.value == SearchScope.ANIME

    /** Popular anime series, loaded the first time the filter is turned on. */
    private val _anime = MutableStateFlow<UiState<List<SearchHit>>>(UiState.Loading)
    val anime: StateFlow<UiState<List<SearchHit>>> = _anime.asStateFlow()
    private var animeLoaded = false

    fun setScope(scope: SearchScope) {
        val before = animeOnly
        _scope.value = scope
        // Films and series are picked out of the results that are there.
        // A switch to or from anime asks a typed query again (see init): the
        // server finds anime past the first page of a mixed search, which
        // narrowing what is shown cannot.
        if (animeOnly && !before && !animeLoaded) loadAnime()
    }

    /** Whether the box holds enough to have searched for anything. */
    val isSearching: StateFlow<Boolean> = _query
        .map { it.trim().length >= MIN_QUERY_LENGTH }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * Provider ids added during this session, with the status the server gave
     * them, so a row can say "Watchlist" rather than just looking pressed.
     */
    private val _added = MutableStateFlow<Map<Long, WatchlistItemResponse.Status>>(emptyMap())
    val added: StateFlow<Map<Long, WatchlistItemResponse.Status>> = _added.asStateFlow()

    /** Provider ids with an add in flight, so a double tap cannot add twice. */
    private val _adding = MutableStateFlow<Set<Long>>(emptySet())
    val adding: StateFlow<Set<Long>> = _adding.asStateFlow()

    /** The provider id of the result being opened, while its import runs. */
    private val _opening = MutableStateFlow<Long?>(null)
    val opening: StateFlow<Long?> = _opening.asStateFlow()

    /**
     * A failure to tell the user about once, then forget: an add or an open
     * that did not work. The list stays on screen, so it is a snackbar rather
     * than an error state.
     */
    private val _actionFailure = MutableStateFlow<ApiResult.Failure?>(null)
    val actionFailure: StateFlow<ApiResult.Failure?> = _actionFailure.asStateFlow()

    /**
     * Titles ready to open, by their internal id.
     *
     * A channel rather than state: navigating is something that happens once,
     * and a state would navigate again every time the screen came back.
     */
    private val _openTitle = Channel<TitleId>(Channel.BUFFERED)
    val openTitle: Flow<TitleId> = _openTitle.receiveAsFlow()

    /** The recent search last picked. */
    private var picked: String? = null

    /** Raised to ask the same question again. */
    private val retries = MutableStateFlow(0)

    init {
        loadTrending()

        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            // Everything that asks, in one place, so that only the newest
            // question has an answer on its way.
            combine(
                // A recent search is whole already: nothing to wait for.
                _query.debounce { if (it == picked) 0L else DEBOUNCE_MS }.map { it.trim() },
                _scope.map { it == SearchScope.ANIME },
                retries,
            ) { text, anime, retry -> Triple(text, anime, retry) }
                .distinctUntilChanged()
                // collectLatest, so a slow response for "brea" is cancelled the
                // moment "break" arrives and cannot overwrite newer results.
                .collectLatest { (text, anime, _) -> runSearch(text, anime) }
        }
    }

    fun pickRecent(text: String) {
        picked = text
        _query.value = text
        rememberSearch()
    }

    fun onQueryChanged(text: String) {
        picked = null
        _query.value = text
    }

    fun clearQuery() {
        _query.value = ""
    }

    fun dismissActionFailure() {
        _actionFailure.value = null
    }

    /**
     * Opens a result, which first means making sure the backend has it.
     *
     * A search hit carries the provider's id, not the backend's, and the two
     * are not interchangeable: passing one as the other opened a 404, or a
     * different title once the numbers collide. Importing is idempotent, so
     * this works whether or not the title is already in the catalogue, and the
     * id that comes back is the only one handed to navigation.
     */
    fun open(hit: SearchHit) {
        if (_opening.value != null) return
        countOpened(hit)
        rememberSearch()

        viewModelScope.launch {
            _opening.value = hit.providerId
            val type = TitleControllerApi.TitleTypeImportTitle.valueOf(hit.titleType.value)
            when (val result = repository.importTitle(type, hit.providerId)) {
                is ApiResult.Success -> _openTitle.send(TitleId(result.value.id))
                is ApiResult.Failure -> _actionFailure.value = result
            }
            _opening.value = null
        }
    }

    /** Results opened since the last search, so reopening one is not counted twice. */
    private val openedResults = mutableSetOf<Pair<Long, SearchHit.TitleType>>()

    /**
     * Counts a search result opened, with its place in the list. Not a
     * trending title: that is not a search.
     */
    private fun countOpened(hit: SearchHit) {
        if (_query.value.trim().length < MIN_QUERY_LENGTH) return
        val hits = _results.value.contentOrNull() ?: return
        val index = hits.indexOfFirst { it.providerId == hit.providerId && it.titleType == hit.titleType }
        if (index < 0 || !openedResults.add(hit.providerId to hit.titleType)) return
        analytics.log(UsageEvent.searchResultOpened(UsageEvent.MediaType.of(hit.titleType.value), index + 1))
    }

    /** Counts an add from here once the server has it. */
    private fun countAdded(hit: SearchHit, status: WatchlistItemResponse.Status) {
        val type = UsageEvent.MediaType.of(hit.titleType.value)
        analytics.log(UsageEvent.titleAdded(type))
        if (status == WatchlistItemResponse.Status.WATCHLIST) {
            analytics.log(UsageEvent.watchlistAdded(type, UsageEvent.AddSource.SEARCH))
        }
    }

    fun retry() {
        viewModelScope.launch {
            when {
                _query.value.trim().length >= MIN_QUERY_LENGTH -> retries.value += 1
                animeOnly -> loadAnime()
                else -> loadTrending()
            }
        }
    }

    private fun loadAnime() {
        animeLoaded = true
        viewModelScope.launch {
            _anime.value = UiState.Loading
            _anime.value = when (val result = repository.popularAnime()) {
                is ApiResult.Success ->
                    result.value.results.let { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
                is ApiResult.Failure -> {
                    animeLoaded = false
                    UiState.Error(result)
                }
            }
        }
    }

    private fun loadTrending() {
        viewModelScope.launch {
            _trending.value = UiState.Loading
            _trending.value = when (val result = repository.trending()) {
                is ApiResult.Success ->
                    result.value.results.let { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
                // Shown as an error rather than as an empty shelf: the screen
                // has nothing else on it, and "nothing is trending this week"
                // is a claim about the world rather than about the network.
                is ApiResult.Failure -> UiState.Error(result)
            }
        }
    }

    /**
     * Adds a hit to the library straight from the results list.
     *
     * The backend imports the title from the provider as part of this call, so
     * there is nothing to do first.
     */
    fun addToLibrary(hit: SearchHit) {
        if (hit.library != null || hit.providerId in _adding.value || hit.providerId in _added.value) return
        rememberSearch()

        viewModelScope.launch {
            _adding.value = _adding.value + hit.providerId
            val request = AddToWatchlist(
                providerId = hit.providerId,
                titleType = AddToWatchlist.TitleType.valueOf(hit.titleType.value),
            )
            when (val result = repository.addToLibrary(request)) {
                is ApiResult.Success -> {
                    _added.value = _added.value + (hit.providerId to result.value.status)
                    countAdded(hit, result.value.status)
                }
                // Said out loud: before, a failed add just left the + button
                // there, which reads as "nothing happened" and invites tapping
                // until something does.
                is ApiResult.Failure -> _actionFailure.value = result
            }
            _adding.value = _adding.value - hit.providerId
        }
    }

    private suspend fun runSearch(text: String, anime: Boolean) {
        if (text.length < MIN_QUERY_LENGTH) {
            // Not an error: an empty search box is the screen's resting state,
            // and one character is on the way to a real query.
            _results.value = UiState.Empty
            _answered.value = ""
            return
        }

        _results.value = when (val current = _results.value) {
            is UiState.Content -> UiState.Refreshing(current.value)
            else -> UiState.Loading
        }

        openedResults.clear()
        val result = repository.search(text, anime = anime)
        _answered.value = "$anime $text"
        _results.value = when (result) {
            is ApiResult.Success -> {
                analytics.log(UsageEvent.search(result.value.results.size))
                result.value.results.let { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
            }
            is ApiResult.Failure -> UiState.Error(result)
        }
    }

    /**
     * Results ticked for a quick status (#159), by provider id, or null when
     * not selecting. The hits themselves are kept, so a selection can be
     * built across several searches ("Lost", then "Fringe") and set at once.
     */
    private val _selection = MutableStateFlow<Map<Long, SearchHit>?>(null)
    val selection: StateFlow<Map<Long, SearchHit>?> = _selection.asStateFlow()

    /** A long press: start selecting, with that result ticked. */
    fun startSelection(hit: SearchHit) {
        _selection.value = mapOf(hit.providerId to hit)
    }

    /** A tap while selecting. Unticking the last one leaves selection. */
    fun toggleSelection(hit: SearchHit) {
        val current = _selection.value ?: return
        _selection.value = (
            if (hit.providerId in current) current - hit.providerId else current + (hit.providerId to hit)
            ).ifEmpty { null }
    }

    fun clearSelection() {
        _selection.value = null
    }

    /** The question before the ticked results are set to Watched (#415). */
    private val _question = MutableStateFlow<WatchedQuestion?>(null)
    val question: StateFlow<WatchedQuestion?> = _question.asStateFlow()

    fun dismissQuestion() {
        _question.value = null
    }

    /** One of the bar's buttons: asks first where a series would lose its place. */
    fun chose(status: QuickStatus) {
        val hits = _selection.value?.values?.toList() ?: return
        val question = if (status == QuickStatus.WATCHED) {
            WatchedQuestion.of(hits) { hit -> _added.value[hit.providerId]?.value ?: hit.library?.status?.value }
        } else {
            null
        }
        if (question == null) applyToSelection(status) else _question.value = question
    }

    /**
     * Gives every ticked result one of the quick statuses, adding those not
     * yet in the library.
     *
     * A result already in the library is updated by its item id. One that is
     * not is added with the status; if the add finds it there after all (it
     * was added from here a moment ago), the status is set with a second
     * call, because the server's add leaves an existing entry as it is.
     */
    fun applyToSelection(status: QuickStatus) {
        val hits = _selection.value?.values?.toList() ?: return
        _selection.value = null
        val update = UpdateWatchlistItem(status = UpdateWatchlistItem.Status.valueOf(status.status.name))

        viewModelScope.launch {
            for (hit in hits) {
                val known = _added.value[hit.providerId]
                    ?: hit.library?.let { entry -> WatchlistItemResponse.Status.entries.firstOrNull { it.value == entry.status.value } }
                if (known == status.status || hit.providerId in _adding.value) continue

                _adding.value = _adding.value + hit.providerId
                val itemId = hit.library?.itemId
                val result = if (itemId != null) {
                    offline.statusChosen(itemId)
                    repository.updateLibraryItem(itemId, update).also {
                        if (it is ApiResult.Success && status.status == WatchlistItemResponse.Status.WATCHLIST) {
                            analytics.log(
                                UsageEvent.watchlistAdded(
                                    UsageEvent.MediaType.of(hit.titleType.value), UsageEvent.AddSource.SEARCH,
                                ),
                            )
                        }
                    }
                } else {
                    val request = AddToWatchlist(
                        providerId = hit.providerId,
                        titleType = AddToWatchlist.TitleType.valueOf(hit.titleType.value),
                        status = AddToWatchlist.Status.valueOf(status.status.name),
                    )
                    when (val added = repository.addToLibrary(request)) {
                        is ApiResult.Success -> {
                            countAdded(hit, status.status)
                            if (added.value.status == status.status) {
                                added
                            } else {
                                offline.statusChosen(added.value.id)
                                repository.updateLibraryItem(added.value.id, update)
                            }
                        }
                        is ApiResult.Failure -> added
                    }
                }
                when (result) {
                    is ApiResult.Success -> _added.value = _added.value + (hit.providerId to result.value.status)
                    is ApiResult.Failure -> _actionFailure.value = result
                }
                _adding.value = _adding.value - hit.providerId
            }
        }
    }
}
