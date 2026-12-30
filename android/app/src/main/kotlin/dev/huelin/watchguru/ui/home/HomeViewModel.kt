package dev.huelin.watchguru.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.MonthlyWrapResponse
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.WrapStore
import dev.huelin.watchguru.data.retryingFirstLoad
import dev.huelin.watchguru.data.withKeptCopyMeanwhile
import dev.huelin.watchguru.ui.components.Refused
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: OfflineRepository,
    private val network: WatchGuruRepository,
    private val wrapStore: WrapStore,
    profileEvents: ProfileEvents,
) : ViewModel() {

    /**
     * Last month in one card (#257), in a month's first week only; null
     * otherwise, once hidden, or when nothing was watched.
     */
    private val _wrap = MutableStateFlow<MonthlyWrapResponse?>(null)
    val wrap: StateFlow<MonthlyWrapResponse?> = _wrap.asStateFlow()

    /** A failed fetch keeps what is shown: the card is a bonus, not the screen. */
    private fun loadWrap() {
        val today = LocalDate.now()
        if (!WrapStore.isShown(today)) {
            _wrap.value = null
            return
        }
        viewModelScope.launch {
            val fetched = (network.monthlyWrap() as? ApiResult.Success)?.value ?: return@launch
            val key = WrapStore.key(fetched.year, fetched.month)
            // The server goes by the account's time zone, the card by this
            // phone's calendar: show it only when both mean the same month.
            _wrap.value = fetched.takeIf {
                it.titles > 0 && key == WrapStore.previousMonthKey(today) && key != wrapStore.dismissed
            }
        }
    }

    fun dismissWrap() {
        val shown = _wrap.value ?: return
        wrapStore.dismiss(shown.year, shown.month)
        _wrap.value = null
    }

    private val _upNext = MutableStateFlow<UiState<List<UpNextResponse>>>(UiState.Loading)
    val upNext: StateFlow<UiState<List<UpNextResponse>>> = _upNext.asStateFlow()

    /**
     * The episodes being marked, so one card can be busy without the rest.
     *
     * By episode, not by series: the moment the reload brings the next one,
     * the card is ready for it, and until then it is not (#414). A card that
     * was live again on the episode just marked took a second tap for a
     * rewatch.
     */
    private val _marking = MutableStateFlow<Set<Long>>(emptySet())
    val marking: StateFlow<Set<Long>> = _marking.asStateFlow()

    /**
     * The last episode marked from this screen, while it can still be undone.
     *
     * Up Next is where accidental marks happen: a stale card, a tap meant for
     * the card itself. The screen turns this into a snackbar with Undo.
     */
    private val _lastMarked = MutableStateFlow<Marked?>(null)
    val lastMarked: StateFlow<Marked?> = _lastMarked.asStateFlow()

    /** A mark the server refused, until the user has been told. */
    private val _refused = MutableStateFlow<Refused?>(null)
    val refused: StateFlow<Refused?> = _refused.asStateFlow()

    /** The series last put on hold or dropped here, while it can still be undone (#461). */
    private val _setAside = MutableStateFlow<SetAside?>(null)
    val setAside: StateFlow<SetAside?> = _setAside.asStateFlow()

    /** Series just taken off the list, which a list made before that still has. */
    private val offList = mutableMapOf<Long, SetAside>()

    /**
     * Series an Undo has put back, which a list made before that lacks: one
     * on its way, or the kept one for as long as the Undo waits for a
     * connection.
     */
    private val backOn = mutableMapOf<Long, SetAside>()

    /** Those of [backOn] whose Undo waits for a connection. */
    private val backLater = mutableSetOf<Long>()

    /** Not once an episode was marked, on whatever screen: the card offers one that is watched. */
    private val SetAside.current: Boolean get() = repository.marksMade(entry.titleId) == marks

    /** A list as it was read, with what was just decided here. */
    private fun List<UpNextResponse>.listed(): List<UpNextResponse> {
        val cards = filterNot { it.titleId in offList }.toMutableList()
        backOn.values
            // Not over a status chosen since, on whatever screen.
            .filter { repository.statusesAsked(it.itemId) in it.asked..it.asked + 1 }
            .filter { it.current }
            .filter { back -> cards.none { it.titleId == back.entry.titleId } }
            .sortedBy { it.place }
            .forEach { cards.add(it.place.coerceIn(0, cards.size), it.entry) }
        return cards
    }

    /** An undo that did not work, for a one-off snackbar. */
    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    /** The taste setup's last answers are on their way (#416). */
    val filling: StateFlow<Boolean> = profileEvents.filling

    private var loading: Job? = null

    init {
        refresh()
        loadWrap()
        // The taste setup (and region changes) can add to the library from
        // outside this screen; reload rather than show the old list.
        // Not quietly, if there was nothing: "they go to Up Next" must not be
        // followed by a screen that says there is nothing (#416).
        viewModelScope.launch { profileEvents.changes.drop(1).collect { refresh(quiet = false) } }
        // A Plex or Trakt sync that finished brought in episodes.
        viewModelScope.launch { profileEvents.watches.drop(1).collect { refresh() } }
    }

    /** Whether [onResume] has fired yet; the first one is the initial load. */
    private var resumedBefore = false

    /**
     * The screen came back to the foreground, or back from another screen.
     *
     * The first resume is skipped because [init] has just loaded, and a second
     * identical request a frame later would only cancel the first.
     */
    fun onResume() {
        if (!resumedBefore) {
            resumedBefore = true
            return
        }
        refresh()
        // A new month may have begun since the app was last in front.
        loadWrap()
    }

    /**
     * Re-reads Up Next.
     *
     * Also called on every return to the screen, not only on first load: the
     * list goes stale the moment an episode is marked anywhere else -- on
     * another phone, from the widget, on the detail screen -- and a stale card
     * is how a second tap on "Mark watched" became an accidental rewatch.
     *
     * @param quiet leaves an empty Up Next as it is until the answer is there
     */
    fun refresh(quiet: Boolean = true) {
        // The newest request wins. Resuming while a load is in flight would
        // otherwise run two, and the slower one would land last.
        loading?.cancel()
        loading = viewModelScope.launch {
            // Content shown so far stays, also when this cancelled a refresh
            // still in flight, so overlapping reloads never flash the skeleton.
            val previous = kept(_upNext.value, quiet)
            _upNext.value = previous?.let { UiState.Refreshing(it) } ?: UiState.Loading
            var copyShown = false
            val result = if (previous == null) {
                withKeptCopyMeanwhile(
                    kept = { repository.lastUpNext()?.takeIf { it.isNotEmpty() } },
                    show = {
                        _upNext.value = UiState.Refreshing(it.listed())
                        copyShown = true
                    },
                ) { retryingFirstLoad { repository.upNext() } }
            } else {
                repository.upNext()
            }
            _upNext.value = when (result) {
                is ApiResult.Success -> {
                    // The Undo has been sent since: the list knows better.
                    if (backLater.isNotEmpty() && repository.pending.value == 0) {
                        backOn -= backLater
                        backLater.clear()
                    }
                    result.value.listed().let { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
                }
                // A failed refresh keeps the cards on screen: this also runs
                // quietly every few minutes, and a blip on the network must
                // not swap Up Next for an error page.
                // Nor may it take away a copy that came up while a first load
                // was slow, also when its last card has been dealt with since.
                is ApiResult.Failure -> when {
                    copyShown -> _upNext.value.contentOrNull().orEmpty()
                        .let { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
                    // As it stands now: a card may have gone meanwhile.
                    previous != null -> _upNext.value.let { now ->
                        if (now is UiState.Empty) now else UiState.Content(now.contentOrNull() ?: previous)
                    }
                    else -> UiState.Error(result)
                }
            }
        }
    }

    /**
     * Marks the shown episode watched and advances the card.
     *
     * The whole point of this screen: record an episode without navigating
     * anywhere. Progress is re-read afterwards rather than guessed, because the
     * server decides what "next" is and the card must not claim otherwise. The
     * tick itself shows with the tap ([marking]) and stays until the next
     * episode is there.
     *
     * @param source a button on Up Next, or a swipe on its row.
     */
    fun markWatched(entry: UpNextResponse, source: UsageEvent.EpisodeSource = UsageEvent.EpisodeSource.UP_NEXT) {
        val episode = entry.nextEpisodeId
        if (episode in _marking.value) return
        // The card moves on from here.
        backOn -= entry.titleId
        _marking.value = _marking.value + episode

        viewModelScope.launch {
            var eventId: Long? = null
            val written = repository.markEpisodeWatched(entry.nextEpisodeId, entry.titleId, source) { eventId = it }
            when (written) {
                OfflineRepository.Written.Sent -> {
                    eventId?.let {
                        // One message at a time, and one Undo: the newest.
                        _setAside.value = null
                        _lastMarked.value = Marked(
                            it, entry.nextEpisodeCode, entry.primaryTitle,
                            finished = entry.watchedEpisodes + 1 == entry.airedEpisodes,
                        )
                    }
                    refresh()
                    awaitRefresh()
                    // Still there only if the reload failed: a card that was
                    // live again on it would be tapped again (#414).
                    takeAway(episode)
                }
                // Queued counts as done from here: it is stored and it will be
                // sent. The card goes (#412): one that stayed was tapped again
                // and became a rewatch. Taken from what is on screen rather
                // than by a reload, which asks the network first and, on the
                // connection that has just failed, takes its time; later
                // reloads leave the episode out for as long as its mark waits.
                // The card comes back with the next episode once the mark has
                // been sent. No undo: there is no server entry yet to take back.
                OfflineRepository.Written.Queued -> takeAway(episode)
                is OfflineRepository.Written.Failed -> _refused.value =
                    Refused(entry.nextEpisodeCode, entry.primaryTitle) { markAgain(entry, source) }.after(_refused.value)
            }
            _marking.value = _marking.value - episode
        }
    }

    /** Only while the card still offers the episode: it may be watched by now. */
    private fun markAgain(entry: UpNextResponse, source: UsageEvent.EpisodeSource) {
        val shown = _upNext.value.contentOrNull().orEmpty()
        if (shown.any { it.nextEpisodeId == entry.nextEpisodeId }) markWatched(entry, source)
    }

    /**
     * Takes a series off Up Next: on hold, or dropped (#461, as #458 on iOS).
     *
     * The card goes with the tap, and Undo puts it back as Watching, also
     * one that was Watched with a new episode out: setting Watched would
     * tick that episode.
     */
    fun setAside(entry: UpNextResponse, status: UpdateWatchlistItem.Status) {
        val itemId = entry.libraryItemId ?: return
        if (entry.titleId in offList) return
        val made = SetAside(
            entry, itemId, status,
            place = _upNext.value.contentOrNull().orEmpty().indexOfFirst { it.titleId == entry.titleId },
            // This one included.
            asked = repository.statusesAsked(itemId) + 1,
            // Without the one still on its way for this very episode: an Undo
            // must not offer it again.
            marks = repository.marksMade(entry.titleId) - if (entry.nextEpisodeId in _marking.value) 1 else 0,
        )
        offList[entry.titleId] = made
        backOn -= entry.titleId
        redraw { it }
        viewModelScope.launch {
            val written = repository.updateLibraryItem(itemId, UpdateWatchlistItem(status = status))
            if (written is OfflineRepository.Written.Failed) {
                offList.remove(entry.titleId, made)
                // Back at once: the list may not load either.
                putBack(made)
                _refused.value = Refused {
                    // Only while it is still listed, and not over a status
                    // chosen since, on whatever screen.
                    val listed = _upNext.value.contentOrNull().orEmpty().any { it.titleId == entry.titleId }
                    if (listed && repository.statusesAsked(itemId) == made.asked) setAside(entry, status)
                }.after(_refused.value)
                refresh()
                return@launch
            }
            _lastMarked.value = null
            _setAside.value = made
            // While the change waits, the repository leaves the series out.
            if (written == OfflineRepository.Written.Sent) {
                refresh()
                awaitRefresh()
            }
            // Unless it was put back and taken off again meanwhile.
            offList.remove(entry.titleId, made)
        }
    }

    /** Puts the series last taken off Up Next back on it. */
    fun undoSetAside() {
        val last = _setAside.value ?: return
        val title = last.entry.titleId
        _setAside.value = null
        // Not over a status chosen since, on whatever screen (#415).
        if (repository.statusesAsked(last.itemId) != last.asked) return
        offList -= title
        backOn[title] = last
        // That was about an earlier Undo.
        backLater -= title
        putBack(last)
        viewModelScope.launch {
            val written = repository.updateLibraryItem(
                last.itemId, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.WATCHING),
            )
            when (written) {
                OfflineRepository.Written.Sent -> {
                    refresh()
                    awaitRefresh()
                    backOn.remove(title, last)
                }
                // Nothing to read yet: the card stays until it was sent.
                OfflineRepository.Written.Queued -> if (backOn[title] === last) backLater += title
                is OfflineRepository.Written.Failed -> {
                    backOn.remove(title, last)
                    redraw { cards -> cards.filterNot { it.titleId == title } }
                    _failure.value = written.failure
                    refresh()
                }
            }
        }
    }

    /** The snackbar has gone; the series stays off the list. */
    fun dismissSetAside() {
        _setAside.value = null
    }

    private fun putBack(back: SetAside) = redraw { cards ->
        if (!back.current || cards.any { it.titleId == back.entry.titleId }) cards
        else cards.toMutableList().apply { add(back.place.coerceIn(0, size), back.entry) }
    }

    /** The cards on screen, changed here; a reload under way goes on. */
    private fun redraw(change: (List<UpNextResponse>) -> List<UpNextResponse>) {
        val shown = _upNext.value
        val cards = change(shown.contentOrNull() ?: if (shown is UiState.Empty) emptyList() else return).listed()
        _upNext.value = when {
            shown is UiState.Refreshing -> UiState.Refreshing(cards)
            cards.isEmpty() -> UiState.Empty
            else -> UiState.Content(cards)
        }
    }

    private fun takeAway(episode: Long) {
        val shown = _upNext.value.contentOrNull() ?: return
        val left = shown.filterNot { it.nextEpisodeId == episode }
        if (left.size == shown.size) return
        _upNext.value = if (left.isEmpty()) UiState.Empty else UiState.Content(left)
    }

    /** Until no reload is under way, whichever one took over from another. */
    private suspend fun awaitRefresh() {
        do {
            val current = loading
            current?.join()
        } while (current !== loading)
    }

    /**
     * Takes back the last mark.
     *
     * Deletes that one history entry rather than unmarking the episode: if the
     * accidental mark was a rewatch, unmarking would also erase the real first
     * viewing. The server makes the episode unwatched again when its last
     * entry goes, and the refresh brings the card back.
     */
    fun undoLastMark() {
        val marked = _lastMarked.value ?: return
        _lastMarked.value = null
        viewModelScope.launch {
            when (val result = network.deleteWatchEvent(marked.eventId, undo = true)) {
                is ApiResult.Success -> refresh()
                is ApiResult.Failure -> _failure.value = result
            }
        }
    }

    /** The snackbar has gone, by timeout or by swipe; the mark stands. */
    fun dismissLastMark() {
        _lastMarked.value = null
    }

    /** The user has been told. */
    fun refusalShown(refused: Refused) {
        if (_refused.value === refused) _refused.value = null
    }

    fun dismissFailure() {
        _failure.value = null
    }

    internal companion object {
        /**
         * What stays on screen while Up Next is read again: the cards, and in
         * a [quiet] refresh the empty screen too, which has a shelf to scroll
         * (#416) and is read again every few minutes. Null for the skeleton.
         */
        fun kept(shown: UiState<List<UpNextResponse>>, quiet: Boolean): List<UpNextResponse>? {
            val cards = shown.contentOrNull() ?: if (shown is UiState.Empty) emptyList() else null
            return cards?.takeIf { quiet || it.isNotEmpty() }
        }
    }

    /** One series put on hold or dropped that may still be put back. */
    data class SetAside(
        val entry: UpNextResponse,
        val itemId: Long,
        val status: UpdateWatchlistItem.Status,
        val place: Int,
        /** How often its status had been chosen by then. */
        val asked: Int,
        /** How often its episodes had been marked by then. */
        val marks: Int,
    )

    /** One mark that may still be undone. */
    data class Marked(
        val eventId: Long,
        val episodeCode: String,
        val title: String,
        /** The last aired episode of the series: said so (#482), and a moment to ask for a rating of the app (#430). */
        val finished: Boolean = false,
    )
}
