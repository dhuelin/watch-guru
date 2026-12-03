package dev.huelin.watchguru.ui.social

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.RecommendationResponse
import dev.huelin.watchguru.api.models.ReportReason
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.UiState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
) : ViewModel() {

    private val _items = MutableStateFlow<UiState<List<RecommendationResponse>>>(UiState.Loading)
    val items: StateFlow<UiState<List<RecommendationResponse>>> = _items.asStateFlow()

    /** A failed dismiss or report, reported once. */
    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /** A report that went through, confirmed once. */
    private val _reported = MutableStateFlow(false)
    val reported: StateFlow<Boolean> = _reported.asStateFlow()

    private var nextPage = 0
    private var exhausted = false
    private var loadingMore = false

    init {
        load()
    }

    fun load() {
        nextPage = 0
        exhausted = false
        _items.value = UiState.Loading
        viewModelScope.launch {
            _items.value = when (val result = social.recommendations(0)) {
                is ApiResult.Success -> {
                    nextPage = 1
                    exhausted = result.value.size < PAGE_SIZE
                    if (result.value.isEmpty()) UiState.Empty else UiState.Content(result.value)
                }
                is ApiResult.Failure -> UiState.Error(result)
            }
            // Finished even if the screen is left at once, so the badge the
            // Friends tab reads on coming back is already cleared.
            (_items.value as? UiState.Content)?.value?.firstOrNull()?.let { newest ->
                withContext(NonCancellable) { social.recommendationsSeen(newest.id) }
            }
        }
    }

    fun loadMore() {
        val shown = (_items.value as? UiState.Content)?.value ?: return
        if (exhausted || loadingMore) return
        loadingMore = true
        viewModelScope.launch {
            val result = social.recommendations(nextPage)
            if (result is ApiResult.Success) {
                nextPage++
                exhausted = result.value.size < PAGE_SIZE
                _items.value = UiState.Content(shown + result.value.filter { new -> shown.none { it.id == new.id } })
            }
            loadingMore = false
        }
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

    fun dismissFailure() {
        _failure.value = null
    }

    fun dismissReported() {
        _reported.value = false
    }
}
