package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Which list a [PeopleListScreen] shows. */
enum class PeopleList(val route: String) {
    FOLLOWERS("followers"),
    FOLLOWING("following"),
    REQUESTS("requests"),
    BLOCKED("blocked"),
    ;

    /** Whether the list belongs to a person, named by handle in the route. */
    val ofPerson: Boolean get() = this == FOLLOWERS || this == FOLLOWING

    companion object {
        fun of(route: String?): PeopleList = entries.firstOrNull { it.route == route } ?: FOLLOWERS
    }
}

/** The server's page size for every people list. */
private const val PAGE_SIZE = 50

/**
 * Followers, following, requests or blocked accounts.
 *
 * Every list arrives a page at a time, the next when the list nears its end.
 */
@HiltViewModel
class PeopleListViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
) : ViewModel() {

    val kind: PeopleList = PeopleList.of(savedStateHandle[Routes.ARG_LIST])
    private val handle: String? = savedStateHandle[Routes.ARG_HANDLE]

    private val _people = MutableStateFlow<UiState<List<SocialUserResponse>>>(UiState.Loading)
    val people: StateFlow<UiState<List<SocialUserResponse>>> = _people.asStateFlow()

    /** Handles with an accept, decline or unblock in flight. */
    private val _pending = MutableStateFlow<Set<String>>(emptySet())
    val pending: StateFlow<Set<String>> = _pending.asStateFlow()

    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /**
     * Requests accepted on this screen: their rows stay, offering to follow
     * back, until the user leaves.
     */
    private val _accepted = MutableStateFlow<Set<String>>(emptySet())
    val accepted: StateFlow<Set<String>> = _accepted.asStateFlow()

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
        // Somebody blocked from a profile opened here leaves the list.
        viewModelScope.launch { social.peopleChanges.drop(1).collect { load() } }
    }

    /**
     * The first page again. Rows already on screen stay while it loads (a
     * pull, or someone blocked elsewhere), and stay if it fails.
     */
    fun load() {
        val gen = ++generation
        if (_people.value is UiState.Content) _refreshing.value = true else _people.value = UiState.Loading
        viewModelScope.launch {
            val result = fetch(0)
            if (gen != generation) return@launch
            _refreshing.value = false
            when (result) {
                is ApiResult.Success -> {
                    nextPage = 1
                    _end.value = ListEnd.after(result.value.size, full = PAGE_SIZE)
                    _people.value = if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                }
                is ApiResult.Failure -> {
                    _end.value = _end.value.afterFailedReload()
                    if (_people.value !is UiState.Content) _people.value = UiState.Error(result)
                }
            }
        }
    }

    /** Called as the last rows come into view. */
    fun loadMore() {
        if (_people.value !is UiState.Content) return
        // Not while the first page loads again: its answer resets the paging.
        if (_end.value != ListEnd.MORE || _refreshing.value) return
        _end.value = ListEnd.LOADING
        val gen = generation
        viewModelScope.launch {
            val result = fetch(nextPage)
            if (gen != generation) return@launch
            when (result) {
                is ApiResult.Success -> {
                    nextPage++
                    _end.value = ListEnd.after(result.value.size, full = PAGE_SIZE)
                    // The rows as they are now: one answered meanwhile stays away.
                    val current = (_people.value as? UiState.Content)?.value.orEmpty()
                    val seen = current.map { it.handle }.toSet()
                    val rows = current + result.value.filter { it.handle !in seen }
                    _people.value = if (rows.isEmpty()) UiState.Empty else UiState.Content(rows)
                }
                is ApiResult.Failure -> _end.value = ListEnd.FAILED
            }
        }
    }

    /** The button under a page that failed. */
    fun retryMore() {
        if (_end.value == ListEnd.FAILED) _end.value = ListEnd.MORE
        loadMore()
    }

    private suspend fun fetch(page: Int): ApiResult<List<SocialUserResponse>> = when (kind) {
        PeopleList.FOLLOWERS -> social.followers(checkNotNull(handle), page)
        PeopleList.FOLLOWING -> social.following(checkNotNull(handle), page)
        PeopleList.REQUESTS -> social.requests(page)
        PeopleList.BLOCKED -> social.blocked(page)
    }

    /**
     * Accepts, and keeps the row to offer following back, the way Instagram
     * does: the moment someone is let in is when following them is wanted.
     */
    fun accept(handle: String) = act(handle) {
        when (val result = social.accept(handle)) {
            is ApiResult.Success -> _accepted.value += handle
            is ApiResult.Failure -> _failure.value = result
        }
    }

    fun followBack(handle: String) = act(handle) {
        when (val result = social.follow(handle)) {
            is ApiResult.Success -> {
                val people = (_people.value as? UiState.Content)?.value.orEmpty()
                _people.value = UiState.Content(
                    people.map { if (it.handle == handle) it.copy(followState = result.value) else it },
                )
            }
            is ApiResult.Failure -> _failure.value = result
        }
    }

    private fun act(handle: String, block: suspend () -> Unit) {
        if (handle in _pending.value) return
        viewModelScope.launch {
            _pending.value += handle
            block()
            _pending.value -= handle
        }
    }

    fun decline(handle: String) = answer(handle) { social.decline(it) }
    fun unblock(handle: String) = answer(handle) { social.unblock(it) }

    /** Does it, then takes the row out of the list: it has been dealt with. */
    private fun answer(handle: String, call: suspend (String) -> ApiResult<Unit>) {
        if (handle in _pending.value) return
        viewModelScope.launch {
            _pending.value += handle
            when (val result = call(handle)) {
                is ApiResult.Success -> {
                    val rest = (_people.value as? UiState.Content)?.value.orEmpty().filter { it.handle != handle }
                    _people.value = if (rest.isEmpty()) UiState.Empty else UiState.Content(rest)
                }
                is ApiResult.Failure -> _failure.value = result
            }
            _pending.value -= handle
        }
    }

    fun dismissFailure() {
        _failure.value = null
    }
}
