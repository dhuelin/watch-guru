package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/** The server's page size for followers and following. */
private const val PAGE_SIZE = 50

/**
 * Followers, following, requests or blocked accounts.
 *
 * Followers and following arrive a page at a time, the next when the list
 * nears its end. Requests and blocks come whole: answering them is the point,
 * and a list that shrinks as it is answered is not one to page through.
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

    private var nextPage = 0
    private var exhausted = false
    private var loadingMore = false

    init {
        load()
    }

    fun load() {
        nextPage = 0
        exhausted = false
        _people.value = UiState.Loading
        viewModelScope.launch {
            _people.value = when (val result = fetch(0)) {
                is ApiResult.Success -> {
                    nextPage = 1
                    exhausted = !kind.ofPerson || result.value.size < PAGE_SIZE
                    if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                }
                is ApiResult.Failure -> UiState.Error(result)
            }
        }
    }

    /** Called as the last rows come into view. */
    fun loadMore() {
        val current = (_people.value as? UiState.Content)?.value ?: return
        if (exhausted || loadingMore) return
        loadingMore = true
        viewModelScope.launch {
            when (val result = fetch(nextPage)) {
                is ApiResult.Success -> {
                    nextPage++
                    exhausted = result.value.size < PAGE_SIZE
                    val seen = current.map { it.handle }.toSet()
                    _people.value = UiState.Content(current + result.value.filter { it.handle !in seen })
                }
                // Left to the next scroll to try again; the rows already
                // shown are still right.
                is ApiResult.Failure -> Unit
            }
            loadingMore = false
        }
    }

    private suspend fun fetch(page: Int): ApiResult<List<SocialUserResponse>> = when (kind) {
        PeopleList.FOLLOWERS -> social.followers(checkNotNull(handle), page)
        PeopleList.FOLLOWING -> social.following(checkNotNull(handle), page)
        PeopleList.REQUESTS -> social.requests()
        PeopleList.BLOCKED -> social.blocked()
    }

    fun accept(handle: String) = answer(handle) { social.accept(it) }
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
