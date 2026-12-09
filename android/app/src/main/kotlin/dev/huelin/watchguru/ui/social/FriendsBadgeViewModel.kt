package dev.huelin.watchguru.ui.social

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.data.SocialRepository
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The number on the Friends tab: follow requests waiting for an answer and
 * recommendations not yet seen, so neither goes unnoticed before push exists.
 */
@HiltViewModel
class FriendsBadgeViewModel @Inject constructor(
    private val social: SocialRepository,
) : ViewModel() {

    val count: StateFlow<Int> = social.badge

    /** On every return to the foreground. */
    fun refresh() {
        viewModelScope.launch { social.refreshBadge() }
    }
}
