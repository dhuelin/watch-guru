package dev.huelin.watchguru.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.models.ReviewWatch
import dev.huelin.watchguru.api.models.StreamingServiceResponse
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.alphabeticalServices
import dev.huelin.watchguru.ui.components.ListEnd
import dev.huelin.watchguru.ui.components.Refused
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.data.UsageEvent
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import javax.inject.Inject

/**
 * The span of days the timeline is scoped to; both bounds inclusive, either
 * one absent meaning "no bound that way".
 */
data class DateRange(val from: LocalDate?, val to: LocalDate?) {

    val isAnyTime: Boolean get() = from == null && to == null

    companion object {
        fun any() = DateRange(null, null)
    }
}

/** Which kinds of viewing the timeline is showing. */
enum class HistoryType(val api: WatchHistoryControllerApi.TypeGetHistory?) {
    ALL(null),
    FILMS(WatchHistoryControllerApi.TypeGetHistory.MOVIE),
    SERIES(WatchHistoryControllerApi.TypeGetHistory.TV_SERIES),
}

/**
 * The user's viewing history, and the place mistakes get corrected.
 *
 * Backed by the append-only watch_event log, which is the real record of what
 * happened -- the watchlist and per-episode state are derived from it. That is
 * also why editing goes to the server rather than being applied here: moving a
 * date changes what those derived rows should say, and two answers to that
 * question is one too many.
 *
 * Filtering is a fresh request rather than a filter over what is already
 * loaded. The list is paged, so filtering a page would search the last fifty
 * viewings and call it a search of the history.
 *
 * The list arrives a page at a time, the next as its last rows come into
 * view (#408); [HistoryPages] keeps count.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    private val analytics: Analytics,
    profileEvents: ProfileEvents,
) : ViewModel() {

    private val _events = MutableStateFlow<UiState<List<WatchEventResponse>>>(UiState.Loading)
    val events: StateFlow<UiState<List<WatchEventResponse>>> = _events.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _type = MutableStateFlow(HistoryType.ALL)
    val type: StateFlow<HistoryType> = _type.asStateFlow()

    private val _serviceId = MutableStateFlow<Long?>(null)
    val serviceId: StateFlow<Long?> = _serviceId.asStateFlow()

    /**
     * The days the timeline is scoped to, both bounds inclusive.
     *
     * Dates rather than instants all the way down: the user picks days, the API
     * takes days, and the server turns the last one into the instant that ends
     * it in their own zone. Converting here would put that arithmetic in three
     * places, each free to disagree about what "the 14th" means.
     */
    private val _range = MutableStateFlow(DateRange.any())
    val range: StateFlow<DateRange> = _range.asStateFlow()

    /**
     * A filter has been used on this screen. From then on the filters stay
     * whatever they leave: a search without a match used to take the search
     * box with it, and with that the only way back (#416).
     */
    private val _narrowed = MutableStateFlow(false)
    val narrowed: StateFlow<Boolean> = _narrowed.asStateFlow()

    /**
     * For the filter row and the edit sheet's picker: with every service that
     * is in the history itself, wherever it is sold (#550).
     */
    private val _services = MutableStateFlow<List<StreamingServiceResponse>>(emptyList())
    val services: StateFlow<List<StreamingServiceResponse>> = _services.asStateFlow()

    /**
     * An entry the user has deleted but the server has not been told about.
     *
     * Deleting waits for the undo snackbar to go: the row disappears at once,
     * and the call is only made when the snackbar times out, is swiped away,
     * or the screen is left. Undo then needs no server call at all, which is
     * the only kind of undo that cannot fail -- re-creating a history entry
     * after the fact would lose which viewing was the rewatch.
     */
    private val _pendingDelete = MutableStateFlow<WatchEventResponse?>(null)
    val pendingDelete: StateFlow<WatchEventResponse?> = _pendingDelete.asStateFlow()

    /** A delete the server refused, for a one-off snackbar. */
    private val _deleteFailure = MutableStateFlow<ApiResult.Failure?>(null)
    val deleteFailure: StateFlow<ApiResult.Failure?> = _deleteFailure.asStateFlow()

    /** Corrections the server would not take, offered again. */
    private val _refused = MutableStateFlow<Refused?>(null)
    val refused: StateFlow<Refused?> = _refused.asStateFlow()

    /** The latest correction of each part of each entry. */
    private val corrections = mutableMapOf<Pair<Long, Part>, Any>()

    private enum class Part { DATE, SERVICE, REVIEW }

    private val pages = HistoryPages()

    /** What the foot of the list shows: nothing, a spinner or a retry. */
    val end: StateFlow<ListEnd> = pages.end

    private val _arrangement = MutableStateFlow(0)

    /**
     * Counts the times other filters brought other rows: the list starts at
     * its top then. By key it would stay with the day it had on top, which is
     * far down once a filter is off again.
     */
    val arrangement: StateFlow<Int> = _arrangement.asStateFlow()

    /** The filters changed, and their first page has not arrived yet. */
    private var rearranging = false

    /**
     * The words the rows were last asked for with, null when that failed: the
     * same words are then worth asking for again.
     */
    private var askedQuery: String? = null

    /** What is searched for: a space typed after a word is no other search. */
    private val words: String get() = _query.value.trim()

    private var loading: Job? = null
    private var loadingMore: Job? = null

    init {
        refresh()
        loadServices()
        watchTheSearchBox()
        // An import or a sync has ended, maybe after its screen was closed:
        // this one may no longer be empty, and may hold other services.
        viewModelScope.launch {
            profileEvents.watches.drop(1).collect {
                if (_events.value is UiState.Empty) {
                    refresh()
                    loadServices()
                }
            }
        }
    }

    /**
     * The first page, as the filters stand now: a pull, a filter, a retry.
     * A pull that fails keeps the list.
     */
    fun refresh() {
        // A pull before the pause in typing is over is that search already.
        if (askedQuery != null && words != askedQuery) rearranging = true
        askedQuery = words
        val asked = asked()
        val sameFilters = !rearranging
        load { if (sameFilters) pages.refresh(asked) else pages.first(asked) }
    }

    /** The first page of other filters, shown from its top. */
    private fun rearrange() {
        rearranging = true
        refresh()
    }

    /**
     * The same rows again, as far down as they are loaded, after one of them
     * was changed. If it fails the list stays: the change itself went
     * through, and an error page would take the place in the list with it.
     * Only when it overtook the first page of other filters is there no
     * list to keep: it is that first page then, and fails as one.
     */
    private fun reload() = load { pages.again() }

    private fun load(read: suspend () -> HistoryPages.Loaded) {
        loading?.cancel()
        loadingMore?.cancel()
        loading = viewModelScope.launch {
            _events.value = when (val current = _events.value) {
                is UiState.Content -> UiState.Refreshing(current.value)
                // A second load while the first is on its way keeps the rows
                // too: the skeleton would flash with every pause in typing.
                is UiState.Refreshing -> current
                else -> UiState.Loading
            }
            when (val loaded = read()) {
                HistoryPages.Loaded.Done -> {
                    if (rearranging) {
                        rearranging = false
                        _arrangement.value++
                    }
                    show()
                }
                // A refresh or a reload that failed left its list, which
                // stays. The first page of other filters left none.
                is HistoryPages.Loaded.Failed ->
                    if (pages.isLoaded) show() else {
                        askedQuery = null
                        _events.value = UiState.Error(loaded.failure)
                    }
                HistoryPages.Loaded.Replaced -> Unit
            }
        }
    }

    /** Called as the last rows come into view. */
    fun loadMore() = more(retry = false)

    /** The button under a page that failed. */
    fun retryMore() = more(retry = true)

    private fun more(retry: Boolean) {
        if (_events.value !is UiState.Content || loadingMore?.isActive == true) return
        loadingMore = viewModelScope.launch {
            if (pages.more(retry) && _events.value is UiState.Content) show()
        }
    }

    /** One page of the history as it is filtered at this moment. */
    private fun asked(): HistoryFetch {
        val range = _range.value
        val type = _type.value.api
        val serviceId = _serviceId.value
        val query = words
        return { after, size ->
            repository.history(
                after = after,
                size = size,
                from = range.from,
                to = range.to,
                type = type,
                serviceId = serviceId,
                query = query,
            )
        }
    }

    /** The loaded rows, without those being deleted. */
    private fun show() {
        val rows = pages.shown
        _events.value = if (rows.isEmpty()) UiState.Empty else UiState.Content(rows)
    }

    /**
     * The rows again after one was hidden or brought back. A load on its way
     * stays on its way and settles with the same rule; an error page stays.
     */
    private fun redraw() {
        when (_events.value) {
            is UiState.Content, UiState.Empty -> show()
            is UiState.Refreshing -> _events.value = UiState.Refreshing(pages.shown)
            else -> Unit
        }
    }

    fun setQuery(query: String) {
        if (_query.value == query) return
        _narrowed.value = true
        _query.value = query
    }

    fun setType(type: HistoryType) {
        if (_type.value == type) return
        _narrowed.value = true
        _type.value = type
        rearrange()
    }

    fun setService(serviceId: Long?) {
        if (_serviceId.value == serviceId) return
        _narrowed.value = true
        _serviceId.value = serviceId
        rearrange()
    }

    /** Scopes the timeline to a span of days, or to all of them. */
    fun setRange(range: DateRange) {
        if (_range.value == range) return
        _narrowed.value = true
        _range.value = range
        rearrange()
    }

    /** Every filter off, from the message that nothing matches. */
    fun showAll() {
        _query.value = ""
        _type.value = HistoryType.ALL
        _serviceId.value = null
        _range.value = DateRange.any()
        rearrange()
    }

    /**
     * Corrects one entry.
     *
     * The server's answer goes into the row at once, and the list is read
     * again after it: moving a date can change which viewing counts as the
     * rewatch. That is the server's arithmetic, and guessing at it here would
     * show something that disagrees with the next refresh.
     */
    fun edit(event: WatchEventResponse, watchedAt: Instant?, serviceId: Long?, review: ReviewWatch? = null) {
        val asked = Any()
        if (watchedAt != null) corrections[event.id to Part.DATE] = asked
        if (serviceId != null) corrections[event.id to Part.SERVICE] = asked
        if (review != null) corrections[event.id to Part.REVIEW] = asked
        viewModelScope.launch {
            // NonCancellable, as a delete: leaving the screen must not drop a
            // note that was typed (#456).
            val result = withContext(NonCancellable) { send(event, watchedAt, serviceId, review) }
            if (result is ApiResult.Failure) {
                // Repeating the half that went through does no harm; what was
                // corrected again since is left out.
                _refused.value = Refused {
                    fun <T> T.ifLatest(part: Part) = takeIf { corrections[event.id to part] === asked }
                    val date = watchedAt.ifLatest(Part.DATE)
                    val service = serviceId.ifLatest(Part.SERVICE)
                    val said = review.ifLatest(Part.REVIEW)
                    if (date != null || service != null || said != null) edit(event, date, service, said)
                }.after(_refused.value)
            }
            // Also after a refusal: the date may have gone through before it.
            reload()
        }
    }

    /** Only what changed; the review replaces rating, mood and note together. */
    private suspend fun send(
        event: WatchEventResponse,
        watchedAt: Instant?,
        serviceId: Long?,
        review: ReviewWatch?,
    ): ApiResult<WatchEventResponse>? {
        val moved = if (watchedAt == null && serviceId == null) null else repository.updateWatchEvent(
            eventId = event.id,
            watchedAt = watchedAt?.atOffset(OffsetDateTime.now(ZoneId.systemDefault()).offset),
            serviceId = serviceId,
        )
        if (moved is ApiResult.Success) correct(moved.value)
        if (moved is ApiResult.Failure || review == null) return moved
        return repository.reviewWatchEvent(event.id, review).also { if (it is ApiResult.Success) correct(it.value) }
    }

    private fun correct(row: WatchEventResponse) {
        pages.correct(row)
        redraw()
    }

    /** The message about [refused] has been read; a newer one stays. */
    fun refusalShown(refused: Refused) {
        if (_refused.value === refused) _refused.value = null
    }

    /**
     * Hides one entry and offers to bring it back.
     *
     * A second delete while the first is still undoable commits the first:
     * only one snackbar shows at a time, and an entry whose undo was never
     * offered must not sit hidden for ever.
     */
    fun delete(event: WatchEventResponse) {
        commitPendingDelete()
        // Also while the list is being read again, which can take a while on
        // a long one: a swipe that did nothing would leave its row swiped away.
        val state = _events.value
        if (state !is UiState.Content && state !is UiState.Refreshing) return
        _pendingDelete.value = event
        pages.hide(event.id)
        redraw()
    }

    /**
     * Brings the hidden entry back. Nothing was sent, so there is nothing to
     * reverse and nothing to ask the server: the row is still among the
     * loaded ones, and the list stays where it was scrolled to.
     */
    fun undoDelete() {
        val event = _pendingDelete.value ?: return
        _pendingDelete.value = null
        pages.unhide(event.id)
        redraw()
    }

    /**
     * Sends the delete the snackbar was holding back.
     *
     * NonCancellable because this is also called as the screen goes away, and
     * a delete the user saw happen must not be dropped halfway because the
     * screen's scope ended. Deleting the last entry for an episode also makes
     * that episode unwatched again -- handled server-side, so a refresh is
     * what surfaces it rather than anything guessed here.
     *
     * The row stays hidden while the delete is on its way and after it went
     * through; only a delete the server refused brings it back.
     */
    fun commitPendingDelete() {
        val event = _pendingDelete.value ?: return
        _pendingDelete.value = null
        viewModelScope.launch {
            val result = withContext(NonCancellable) { repository.deleteWatchEvent(event.id) }
            when (result) {
                is ApiResult.Success -> {
                    analytics.log(if (event.episodeId == null) UsageEvent.FILM_UNWATCHED else UsageEvent.EPISODE_UNWATCHED)
                    reload()
                }
                is ApiResult.Failure -> {
                    // Back at once, not when the reload ends: the snackbar
                    // says the delete failed, and the row should be there.
                    pages.unhide(event.id)
                    redraw()
                    _deleteFailure.value = result
                    reload()
                }
            }
        }
    }

    fun dismissDeleteFailure() {
        _deleteFailure.value = null
    }

    private fun loadServices() {
        viewModelScope.launch {
            val result = repository.streamingServices(withHistory = true)
            if (result is ApiResult.Success) {
                // A to Z: both pickers search, and a name is what is looked for.
                _services.value = alphabeticalServices(result.value)
            }
        }
    }

    /**
     * A request per pause in typing, not per keystroke.
     *
     * The first value is dropped because it is the empty box the screen opens
     * with, and re-fetching the unfiltered history a moment after loading it
     * would be two requests for one screen.
     */
    private fun watchTheSearchBox() {
        viewModelScope.launch {
            // Not again when a chip or "Show all" has asked with these words.
            _query.drop(1).debounce(300).collect { if (words != askedQuery) rearrange() }
        }
    }
}
