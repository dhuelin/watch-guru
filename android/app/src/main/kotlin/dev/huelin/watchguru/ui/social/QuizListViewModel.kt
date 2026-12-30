package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.QuizLevel
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val QUIZ_PAGE_SIZE = 30

/**
 * Quizzes to take: every one the caller may see, or those about one title.
 * Also used, about one title, by the title detail's quiz section.
 */
@HiltViewModel
class QuizListViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val social: SocialRepository,
) : ViewModel() {

    /** The title the list is about; null for all of them. */
    val titleId: Long? = savedStateHandle.get<Long>(Routes.ARG_TITLE_ID)?.takeIf { it > 0 }

    private val _items = MutableStateFlow<UiState<List<QuizSummaryResponse>>>(UiState.Loading)
    val items: StateFlow<UiState<List<QuizSummaryResponse>>> = _items.asStateFlow()

    /** Whether the caller may write one: in Friends, up to date, not hidden. */
    private val _canWrite = MutableStateFlow(false)
    val canWrite: StateFlow<Boolean> = _canWrite.asStateFlow()

    /** How a title's quizzes are ordered: best rated first, as on Sporcle or Kahoot. */
    private val _sort = MutableStateFlow(QuizControllerApi.SortListQuizzes.TOP)
    val sort: StateFlow<QuizControllerApi.SortListQuizzes> = _sort.asStateFlow()

    /** Only quizzes this hard; null for all. */
    private val _level = MutableStateFlow<QuizLevel?>(null)
    val level: StateFlow<QuizLevel?> = _level.asStateFlow()

    private val _end = MutableStateFlow(ListEnd.COMPLETE)

    /** What the foot of the list shows: nothing, a spinner or a retry. */
    val end: StateFlow<ListEnd> = _end.asStateFlow()

    private var nextPage = 0

    /** The end of the list came into view while it was read again: the next page is asked for after. */
    private var moreWanted = false
    private var generation = 0

    /** A pull to refresh in flight, with the rows still on screen (#343). */
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    init {
        load()
    }

    fun setSort(sort: QuizControllerApi.SortListQuizzes) {
        if (_sort.value == sort) return
        _sort.value = sort
        _items.value = UiState.Loading
        load()
    }

    fun setLevel(level: QuizLevel?) {
        if (_level.value == level) return
        _level.value = level
        _items.value = UiState.Loading
        load()
    }

    /** The order asked of the server: the server's own for the list of all quizzes. */
    private val sortParam get() = if (titleId == null) null else _sort.value

    /** Loads the first page again; what is shown stays until it is there. */
    fun load() = read(pages = 1)

    /**
     * Back on the list: every page shown is read again, so the place in it is
     * kept and a score taken meanwhile appears.
     */
    fun returned() = read(pages = nextPage.coerceAtLeast(1))

    private fun read(pages: Int) {
        val gen = ++generation
        // A page on its way to rows still shown is dropped here, and asked for again after.
        moreWanted = (moreWanted || _end.value == ListEnd.LOADING) && _items.value is UiState.Content
        if (_items.value is UiState.Error) _items.value = UiState.Loading
        _refreshing.value = _items.value is UiState.Content || _items.value is UiState.Empty
        viewModelScope.launch {
            // By id: a row that moves between two pages meanwhile is there once.
            val rows = LinkedHashMap<Long, QuizSummaryResponse>()
            var page = 0
            var last = false
            var failure: ApiResult.Failure? = null
            while (page < pages && !last && failure == null) {
                val result = social.quizzes(titleId, page, sortParam, _level.value)
                if (gen != generation) return@launch
                when (result) {
                    is ApiResult.Success -> {
                        result.value.forEach { rows[it.id] = it }
                        last = result.value.size < QUIZ_PAGE_SIZE
                        page++
                    }
                    is ApiResult.Failure -> failure = result
                }
            }
            _refreshing.value = false
            val failed = failure
            if (failed != null) {
                _end.value = _end.value.afterFailedReload()
                // Rows already shown stay, and so does where their next page
                // starts. So does "none yet": in its place an error took the
                // whole section off the title page.
                val shown = _items.value
                if (shown !is UiState.Content && shown !is UiState.Empty) _items.value = UiState.Error(failed)
                return@launch
            }
            nextPage = page
            _end.value = if (last) ListEnd.COMPLETE else ListEnd.MORE
            _items.value = if (rows.isEmpty()) UiState.Empty else UiState.Content(rows.values.toList())
            if (moreWanted) loadMore()
        }
        viewModelScope.launch {
            // Not known just now: the button stays as it was.
            val status = social.recentStatus() as? ApiResult.Success ?: return@launch
            val own = status.value.profile
            // Not for "only me": nobody else could see the quiz.
            _canWrite.value = own != null && own.guidelinesAccepted && !own.hidden &&
                own.visibility != dev.huelin.watchguru.api.models.Visibility.ONLY_ME
        }
    }

    fun loadMore() {
        val shown = (_items.value as? UiState.Content)?.value ?: return
        // Not while the list is read again: its answer resets the paging.
        if (_refreshing.value) {
            moreWanted = true
            return
        }
        moreWanted = false
        if (_end.value != ListEnd.MORE) return
        _end.value = ListEnd.LOADING
        val gen = generation
        viewModelScope.launch {
            val result = social.quizzes(titleId, nextPage, sortParam, _level.value)
            if (gen != generation) return@launch
            if (result is ApiResult.Success) {
                nextPage++
                _end.value = ListEnd.after(result.value.size, full = QUIZ_PAGE_SIZE)
                _items.value = UiState.Content(shown + result.value.filter { new -> shown.none { it.id == new.id } })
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
