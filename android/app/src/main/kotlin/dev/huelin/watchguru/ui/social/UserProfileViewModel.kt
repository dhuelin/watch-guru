package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.FollowState
import dev.huelin.watchguru.api.models.ReportReason
import dev.huelin.watchguru.api.models.FeedItemResponse
import dev.huelin.watchguru.api.models.SocialProfileResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialCodes
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.data.socialCode
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Somebody's profile, and everything one can do about them: follow, stop,
 * remove them as a follower, block, report.
 *
 * Not optimistic. A follow can come back as a request rather than a follow,
 * and only the server knows which, so the button shows what the server said.
 */
@HiltViewModel
class UserProfileViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
) : ViewModel() {

    val handle: String = checkNotNull(savedStateHandle[Routes.ARG_HANDLE])

    private val _profile = MutableStateFlow<UiState<SocialProfileResponse>>(UiState.Loading)
    val profile: StateFlow<UiState<SocialProfileResponse>> = _profile.asStateFlow()

    /** What they have watched lately, when they share it with the caller; null while unknown or not shared. */
    private val _watching = MutableStateFlow<List<FeedItemResponse>?>(null)
    val watching: StateFlow<List<FeedItemResponse>?> = _watching.asStateFlow()

    /**
     * A moderator has barred the caller from Friends: an invite to create a
     * profile could only fail (#572). Set before [profile] says that one is
     * needed; while unknown, what was known before stands.
     */
    private val _banned = MutableStateFlow(false)
    val banned: StateFlow<Boolean> = _banned.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Something to say once in a snackbar. */
    sealed interface Event {
        data class Failed(val failure: ApiResult.Failure) : Event
        data object Reported : Event
        /**
         * Blocked: the screen closes, since the profile is no longer the
         * caller's to see; first, when [offerReport], it offers to report too.
         */
        data class Blocked(val offerReport: Boolean) : Event
    }

    private val _event = MutableStateFlow<Event?>(null)
    val event: StateFlow<Event?> = _event.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _profile.value = when (val result = social.profile(handle)) {
                is ApiResult.Success -> UiState.Content(result.value)
                is ApiResult.Failure -> {
                    if (result.socialCode == SocialCodes.PROFILE_REQUIRED) {
                        (social.status() as? ApiResult.Success)?.let { _banned.value = it.value.banned == true }
                    }
                    UiState.Error(result)
                }
            }
            loadWatching()
        }
    }

    /**
     * Back on screen: one's own profile after an edit, or counts after
     * following somebody from a list opened here. What is shown stays if it fails.
     * A profile that needed the caller to have one first is asked for again.
     */
    fun returned() {
        val refused = (_profile.value as? UiState.Error)?.failure
        if (refused?.socialCode == SocialCodes.PROFILE_REQUIRED) return load()
        if (_busy.value || _profile.value !is UiState.Content) return
        viewModelScope.launch {
            val fresh = social.profile(handle)
            // Not over a follow tapped meanwhile: it reads the counts itself.
            if (fresh is ApiResult.Success && !_busy.value) {
                _profile.value = UiState.Content(fresh.value)
                loadWatching()
            }
        }
    }

    private suspend fun loadWatching() {
        val shown = (_profile.value as? UiState.Content)?.value
        _watching.value = if (shown?.watchingVisible == true) {
            (social.watching(handle, null) as? ApiResult.Success)?.value?.items
        } else {
            null
        }
    }

    /** Follow, or ask to; the screen confirms before it calls [unfollow]. */
    fun follow() = act {
        when (val result = social.follow(handle)) {
            is ApiResult.Success -> update { copy(followState = result.value) }.also { reloadCounts() }
            is ApiResult.Failure -> fail(result)
        }
    }

    /** Stop following, or withdraw a request. */
    fun unfollow() = act {
        when (val result = social.unfollow(handle)) {
            is ApiResult.Success -> update { copy(followState = FollowState.NONE) }.also { reloadCounts() }
            is ApiResult.Failure -> fail(result)
        }
    }

    /** Answers their request from the profile, not only from the requests list. */
    fun acceptRequest() = act {
        when (val result = social.accept(handle)) {
            is ApiResult.Success -> reloadCounts()
            is ApiResult.Failure -> fail(result)
        }
    }

    fun declineRequest() = act {
        when (val result = social.decline(handle)) {
            is ApiResult.Success -> update { copy(requestedYou = false) }
            is ApiResult.Failure -> fail(result)
        }
    }

    fun removeFollower() = act {
        when (val result = social.removeFollower(handle)) {
            is ApiResult.Success -> update { copy(followsYou = false) }.also { reloadCounts() }
            is ApiResult.Failure -> fail(result)
        }
    }

    /** [offerReport] false when the block itself came from the offer after a report. */
    fun block(offerReport: Boolean = true) = act {
        when (val result = social.block(handle)) {
            is ApiResult.Success -> _event.value = Event.Blocked(offerReport)
            is ApiResult.Failure -> fail(result)
        }
    }

    fun report(reason: ReportReason, note: String?) = act {
        when (val result = social.report(handle, reason, note)) {
            is ApiResult.Success -> _event.value = Event.Reported
            is ApiResult.Failure -> fail(result)
        }
    }

    fun consumeEvent() {
        _event.value = null
    }

    private fun act(block: suspend () -> Unit) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            block()
            _busy.value = false
        }
    }

    private fun update(change: SocialProfileResponse.() -> SocialProfileResponse) {
        (_profile.value as? UiState.Content)?.let { _profile.value = UiState.Content(it.value.change()) }
    }

    /** Counts and list access change with a follow; the server has them right. */
    private suspend fun reloadCounts() {
        (social.profile(handle) as? ApiResult.Success)?.let { _profile.value = UiState.Content(it.value) }
        // A follow accepted or ended changes whether their watching is open to the caller.
        loadWatching()
    }

    private fun fail(failure: ApiResult.Failure) {
        _event.value = Event.Failed(failure)
    }
}
