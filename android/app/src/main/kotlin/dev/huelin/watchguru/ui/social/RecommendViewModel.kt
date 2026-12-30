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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The server's limits on one recommendation. */
internal const val RECOMMEND_RECIPIENTS_MAX = 20
internal const val RECOMMEND_NOTE_MAX = 200
private const val PAGE_SIZE = 50
private const val SEARCH_DEBOUNCE_MILLIS = 300L

/**
 * Recommending the title on screen to some of one's followers.
 *
 * Lives beside the title detail rather than in Friends, because that is where
 * one decides a title is worth passing on. Offered only to someone with a
 * profile they may use: there is nobody to send it to otherwise.
 */
@HiltViewModel
class RecommendViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
) : ViewModel() {

    private val titleId: Long = checkNotNull(savedStateHandle[Routes.ARG_TITLE_ID])

    /** The caller's handle when they may recommend; null hides the action. */
    private val _ownHandle = MutableStateFlow<String?>(null)
    val ownHandle: StateFlow<String?> = _ownHandle.asStateFlow()

    private val _followers = MutableStateFlow<UiState<List<SocialUserResponse>>>(UiState.Loading)
    val followers: StateFlow<UiState<List<SocialUserResponse>>> = _followers.asStateFlow()
    private val _end = MutableStateFlow(ListEnd.COMPLETE)

    /** What the foot of the list shows: nothing, a spinner or a retry. */
    val end: StateFlow<ListEnd> = _end.asStateFlow()

    private var nextPage = 0
    private var loading: Job? = null
    private var loadingMoreJob: Job? = null
    /** Bumped by every new search, so a page that belongs to an older one is dropped. */
    private var generation = 0

    /** What the search field holds; the list is narrowed on the server. */
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _note = MutableStateFlow("")
    val note: StateFlow<String> = _note.asStateFlow()

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    /** How many people the last recommendation went to, reported once on the title screen. */
    private val _sent = MutableStateFlow<Int?>(null)
    val sent: StateFlow<Int?> = _sent.asStateFlow()

    /** A failed send, shown in the sheet, which stays open so it can be tried again. */
    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    init {
        viewModelScope.launch {
            val own = (social.recentStatus() as? ApiResult.Success)?.value?.profile
            _ownHandle.value = own?.takeIf { it.guidelinesAccepted && !it.hidden }?.handle
        }
    }

    /** Called as the sheet opens: a fresh choice each time. */
    fun start() {
        _selected.value = emptySet()
        _note.value = ""
        _failure.value = null
        _query.value = ""
        loadFollowers()
    }

    /** Chosen people stay chosen while a search hides them. */
    fun setQuery(value: String) {
        val changed = value.trim() != _query.value.trim()
        _query.value = value
        if (changed) loadFollowers(debounce = true)
    }

    private fun searched(): String? = _query.value.trim().ifEmpty { null }

    fun loadFollowers() = loadFollowers(debounce = false)

    private fun loadFollowers(debounce: Boolean) {
        val handle = _ownHandle.value ?: return
        val query = searched()
        // The newest search wins: one still running is dropped, and so is
        // a next page of the one before.
        loading?.cancel()
        loadingMoreJob?.cancel()
        val mine = ++generation
        // No next page until this search's first one is in: the list on
        // screen meanwhile belongs to the old search.
        nextPage = 0
        _end.value = ListEnd.COMPLETE
        loading = viewModelScope.launch {
            // A pause while typing, so each letter is not a request.
            if (debounce && query != null) delay(SEARCH_DEBOUNCE_MILLIS)
            // The list stays while a search runs, rather than a spinner per letter.
            if (_followers.value !is UiState.Content) _followers.value = UiState.Loading
            val result = social.followers(handle, 0, query)
            if (mine != generation) return@launch
            _followers.value = when (result) {
                is ApiResult.Success -> {
                    nextPage = 1
                    _end.value = ListEnd.after(result.value.size, full = PAGE_SIZE)
                    if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                }
                is ApiResult.Failure -> UiState.Error(result)
            }
        }
    }

    fun loadMoreFollowers() {
        val handle = _ownHandle.value ?: return
        val shown = (_followers.value as? UiState.Content)?.value ?: return
        if (_end.value != ListEnd.MORE) return
        _end.value = ListEnd.LOADING
        val query = searched()
        val mine = generation
        loadingMoreJob = viewModelScope.launch {
            val result = social.followers(handle, nextPage, query)
            // Another search started meanwhile: this page belongs to the old one.
            if (mine != generation) return@launch
            if (result is ApiResult.Success) {
                nextPage++
                _end.value = ListEnd.after(result.value.size, full = PAGE_SIZE)
                _followers.value = UiState.Content(shown + result.value.filter { new -> shown.none { it.handle == new.handle } })
            } else {
                _end.value = ListEnd.FAILED
            }
        }
    }

    /** The button under a page that failed. */
    fun retryMore() {
        if (_end.value == ListEnd.FAILED) _end.value = ListEnd.MORE
        loadMoreFollowers()
    }

    fun toggle(handle: String) {
        val current = _selected.value
        _selected.value = when {
            handle in current -> current - handle
            current.size >= RECOMMEND_RECIPIENTS_MAX -> current
            else -> current + handle
        }
    }

    /** Kept to the server's limit, counted as it counts: in code points, never splitting one. */
    fun setNote(value: String) {
        _note.value = if (value.codePointCount(0, value.length) <= RECOMMEND_NOTE_MAX) {
            value
        } else {
            value.substring(0, value.offsetByCodePoints(0, RECOMMEND_NOTE_MAX))
        }
    }

    /** Sends it; [onDone] closes the sheet once the server has it. */
    fun send(onDone: () -> Unit) {
        val to = _selected.value.toList()
        if (to.isEmpty() || _sending.value) return
        _sending.value = true
        _failure.value = null
        viewModelScope.launch {
            when (val result = social.recommend(to, titleId, _note.value)) {
                is ApiResult.Success -> {
                    _sent.value = to.size
                    onDone()
                }
                is ApiResult.Failure -> _failure.value = result
            }
            _sending.value = false
        }
    }

    fun dismissSent() {
        _sent.value = null
    }

    fun dismissFailure() {
        _failure.value = null
    }
}
