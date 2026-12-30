package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.LikeActivityResponse
import dev.huelin.watchguru.api.models.SocialUserResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private const val LIKES_PAGE_SIZE = 20

/**
 * Who liked what the caller watched (#186). Opening the list clears the
 * likes part of the Friends badge, up to the newest like shown, so one that
 * arrives meanwhile keeps it.
 */
@HiltViewModel
class LikesViewModel @Inject constructor(
    private val social: SocialRepository,
) : ViewModel() {

    private val _items = MutableStateFlow<UiState<List<LikeActivityResponse>>>(UiState.Loading)
    val items: StateFlow<UiState<List<LikeActivityResponse>>> = _items.asStateFlow()

    private val _end = MutableStateFlow(ListEnd.COMPLETE)

    /** What the foot of the list shows: nothing, a spinner or a retry. */
    val end: StateFlow<ListEnd> = _end.asStateFlow()

    private var nextPage = 0

    /** Bumped by each [load], so a page asked for before a refresh is dropped. */
    private var generation = 0

    init {
        load()
    }

    fun load() {
        val asked = ++generation
        val current = _items.value.contentOrNull()
        _items.value = if (current != null) UiState.Refreshing(current) else UiState.Loading
        viewModelScope.launch {
            val result = social.likes(0)
            if (asked != generation) return@launch
            _items.value = when (result) {
                is ApiResult.Success -> {
                    nextPage = 1
                    _end.value = ListEnd.after(result.value.size, full = LIKES_PAGE_SIZE)
                    if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                }
                // A failed pull keeps what is on screen.
                is ApiResult.Failure -> {
                    _end.value = _end.value.afterFailedReload()
                    if (current != null) UiState.Content(current) else UiState.Error(result)
                }
            }
            // Finished even if the screen is left at once, so the badge the
            // Friends tab reads on coming back is already cleared.
            (_items.value as? UiState.Content)?.value?.firstOrNull()?.let { newest ->
                withContext(NonCancellable) { social.likesSeen(newest.likedAt) }
            }
        }
    }

    fun loadMore() {
        val shown = (_items.value as? UiState.Content)?.value ?: return
        if (_end.value != ListEnd.MORE) return
        _end.value = ListEnd.LOADING
        val asked = generation
        viewModelScope.launch {
            val result = social.likes(nextPage)
            if (asked != generation) return@launch
            if (result is ApiResult.Success) {
                nextPage++
                _end.value = ListEnd.after(result.value.size, full = LIKES_PAGE_SIZE)
                // Pages are by offset: a like arriving in between pushes the
                // last row onto the next page too, and a repeated key crashes
                // the list.
                _items.value = UiState.Content((shown + result.value).distinctBy { it.viewingId to it.person.handle })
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
}

/** Who liked one of the caller's own viewings (#186). Only its owner gets here. */
@HiltViewModel
class LikersViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
) : ViewModel() {

    private val viewingId: Long = checkNotNull(savedStateHandle[Routes.ARG_VIEWING_ID])

    private val _people = MutableStateFlow<UiState<List<SocialUserResponse>>>(UiState.Loading)
    val people: StateFlow<UiState<List<SocialUserResponse>>> = _people.asStateFlow()

    init {
        load()
    }

    fun load() {
        _people.value = UiState.Loading
        viewModelScope.launch {
            _people.value = when (val result = social.likers(viewingId)) {
                is ApiResult.Success -> if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                is ApiResult.Failure -> UiState.Error(result)
            }
        }
    }
}
