package dev.huelin.watchguru.ui.taste

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.api.models.TasteCard
import dev.huelin.watchguru.api.models.TastePreferences
import dev.huelin.watchguru.api.models.TasteProfileResponse
import dev.huelin.watchguru.api.models.TasteSwipe
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.TasteRepository
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.WatchGuruRepository
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** The steps of the taste setup, in order. */
enum class TasteStep { WELCOME, PICKS, DECK, SUMMARY }

enum class TasteVerdict(val api: TasteSwipe.Verdict) {
    SEEN(TasteSwipe.Verdict.SEEN),
    WANT(TasteSwipe.Verdict.WANT),
    NOT_INTERESTED(TasteSwipe.Verdict.NOT_INTERESTED),
    SKIP(TasteSwipe.Verdict.SKIP),
}

/**
 * The swipe-based taste setup (#120): whether it is open, the deck, and undo.
 *
 * Scoped to the Activity, since it sits above the navigation host and is
 * opened both after sign-in and from Profile. Swipes are sent one after
 * another in the order they were made, so an undo never overtakes the swipe
 * it takes back.
 */
@HiltViewModel
class TasteViewModel @Inject constructor(
    private val repository: TasteRepository,
    private val titles: WatchGuruRepository,
    private val profileEvents: ProfileEvents,
    private val analytics: Analytics,
) : ViewModel() {

    /** @param stillWatching a series marked as watched that is in progress, so that Up Next keeps it */
    data class Swiped(val card: TasteCard, val verdict: TasteVerdict, val stillWatching: Boolean = false) {
        /** A series somebody has seen: the summary asks whether they still watch it. */
        val watchedSeries: Boolean
            get() = verdict == TasteVerdict.SEEN && card.titleType != TasteCard.TitleType.MOVIE
    }

    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open.asStateFlow()

    /** Whether it is known if this account gets the setup; also after a failure. */
    private val _checked = MutableStateFlow(false)
    val checked: StateFlow<Boolean> = _checked.asStateFlow()

    private val _step = MutableStateFlow(TasteStep.WELCOME)
    val step: StateFlow<TasteStep> = _step.asStateFlow()

    /** Whether the setup was opened from Profile, which starts at the quick picks. */
    private var fromProfile = false

    private val _cards = MutableStateFlow<List<TasteCard>>(emptyList())
    val cards: StateFlow<List<TasteCard>> = _cards.asStateFlow()

    private val _history = MutableStateFlow<List<Swiped>>(emptyList())
    val history: StateFlow<List<Swiped>> = _history.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    private val _profile = MutableStateFlow<TasteProfileResponse?>(null)
    val profile: StateFlow<TasteProfileResponse?> = _profile.asStateFlow()

    private val _kinds = MutableStateFlow(TastePreferences.Kinds.BOTH)
    val kinds: StateFlow<TastePreferences.Kinds> = _kinds.asStateFlow()

    private val _genres = MutableStateFlow<Set<TastePreferences.Genres>>(emptySet())
    val genres: StateFlow<Set<TastePreferences.Genres>> = _genres.asStateFlow()

    private val _lastAction = MutableStateFlow<TasteVerdict?>(null)
    val lastAction: StateFlow<TasteVerdict?> = _lastAction.asStateFlow()

    /** The last swipe was a series marked as seen: the caption offers "still watching". */
    private val _canMarkStillWatching = MutableStateFlow(false)
    val canMarkStillWatching: StateFlow<Boolean> = _canMarkStillWatching.asStateFlow()

    /** Answers that did not reach the server even after retrying. */
    private val _unsaved = MutableStateFlow(0)
    val unsaved: StateFlow<Int> = _unsaved.asStateFlow()

    /** A card's details being opened: shows a spinner and ignores repeat taps. */
    private val _openingDetails = MutableStateFlow(false)
    val openingDetails: StateFlow<Boolean> = _openingDetails.asStateFlow()

    /** Opening a card's full details, once the catalogue id has been resolved. */
    data class OpenDetails(val titleId: Long, val cardKey: String)

    private val _details = MutableStateFlow<OpenDetails?>(null)
    val details: StateFlow<OpenDetails?> = _details.asStateFlow()

    val suggested = 30

    private var queue: Job? = null
    private val seenKeys = mutableSetOf<String>()

    /**
     * Bumped when the quick picks change: a batch asked for before that is in
     * the old genres and is dropped when it arrives.
     */
    private var generation = 0
    private var loadingGeneration: Int? = null

    /** After sign-in: a new account (never finished or skipped) gets the setup. */
    fun checkOnboarding() {
        // Asked anew for whoever signs in next in this process.
        _checked.value = false
        viewModelScope.launch {
            val result = repository.profile()
            if (result is ApiResult.Success && result.value.onboardedAt == null && !_open.value) {
                start(fromProfile = false)
            }
            // After it was opened: what waits for an answer without a setup
            // must not see one.
            _checked.value = true
        }
    }

    /** From Profile, "Tune your taste". */
    fun openFromProfile() = start(fromProfile = true)

    private fun start(fromProfile: Boolean) {
        this.fromProfile = fromProfile
        _cards.value = emptyList()
        _history.value = emptyList()
        _lastAction.value = null
        _failure.value = null
        _canMarkStillWatching.value = false
        _unsaved.value = 0
        seenKeys.clear()
        _step.value = if (fromProfile) TasteStep.PICKS else TasteStep.WELCOME
        _open.value = true
        analytics.logOnceConsented(UsageEvent.TASTE_SETUP_STARTED)
        viewModelScope.launch {
            val result = repository.profile()
            if (result is ApiResult.Success) {
                _profile.value = result.value
                _kinds.value = TastePreferences.Kinds.entries
                    .firstOrNull { it.value == result.value.kinds.value && it != TastePreferences.Kinds.unknown_default_open_api }
                    ?: TastePreferences.Kinds.BOTH
                _genres.value = result.value.genres
                    .mapNotNull { g -> TastePreferences.Genres.entries.firstOrNull { it.value == g.value } }
                    .toSet()
            }
            loadMoreIfNeeded()
        }
    }

    val startsAtPicks: Boolean get() = fromProfile

    fun goTo(step: TasteStep) {
        _step.value = step
    }

    fun setKinds(kinds: TastePreferences.Kinds) {
        _kinds.value = kinds
    }

    fun toggleGenre(genre: TastePreferences.Genres) {
        _genres.value = if (genre in _genres.value) _genres.value - genre else _genres.value + genre
    }

    /** Saves the quick picks and starts the deck over in their genres. */
    fun savePicksAndStart() {
        _step.value = TasteStep.DECK
        generation += 1
        // The deck loaded before the picks is in the wrong genres now.
        _cards.value = emptyList()
        val preferences = TastePreferences(genres = _genres.value.sortedBy { it.value }, kinds = _kinds.value)
        enqueue { retrying { repository.savePreferences(preferences) } }
        loadMoreIfNeeded()
    }

    /** Keeps a few cards ahead so the deck never stalls on the network. */
    fun loadMoreIfNeeded() {
        if (_cards.value.size > 4 || loadingGeneration == generation) return
        val mine = generation
        loadingGeneration = mine
        _loading.value = true
        viewModelScope.launch {
            // Waits for swipes (and picks) still on their way, or the server
            // would send some of those titles again, or the old genres.
            queue?.join()
            val result = repository.deck(10)
            if (mine == generation) {
                when (result) {
                    is ApiResult.Success -> {
                        _failure.value = null
                        val shown = _cards.value.map(::key).toSet()
                        _cards.value = _cards.value +
                            result.value.filter { key(it) !in shown && key(it) !in seenKeys }
                    }
                    is ApiResult.Failure -> _failure.value = result
                }
            }
            if (loadingGeneration == mine) {
                loadingGeneration = null
                _loading.value = false
            }
        }
    }

    /**
     * Sorts the top card, but only if it is still the one the person decided
     * on: an animation or a details screen can outlive the card it was for.
     */
    fun swipe(verdict: TasteVerdict, cardKey: String): Boolean {
        val card = _cards.value.firstOrNull() ?: return false
        if (key(card) != cardKey) return false
        _cards.value = _cards.value.drop(1)
        _history.value = _history.value + Swiped(card, verdict)
        seenKeys += key(card)
        _lastAction.value = verdict
        _canMarkStillWatching.value = verdict == TasteVerdict.SEEN && card.titleType != TasteCard.TitleType.MOVIE
        send(card, verdict, stillWatching = null)
        val learnNow = _history.value.size % 5 == 0
        if (learnNow) refreshProfile()
        loadMoreIfNeeded()
        return true
    }

    /**
     * The series just swiped as seen is one the person is still watching: in
     * progress rather than finished, so Up Next keeps it.
     */
    fun markStillWatching() {
        val last = _history.value.lastOrNull() ?: return
        if (!_canMarkStillWatching.value || last.verdict != TasteVerdict.SEEN) return
        setStillWatching(key(last.card), true)
    }

    /**
     * The same from the summary, for any series of this sitting, and back
     * (#416): the offer under the card goes with the next swipe.
     */
    fun setStillWatching(cardKey: String, on: Boolean) {
        val swiped = _history.value.firstOrNull { key(it.card) == cardKey && it.watchedSeries } ?: return
        if (swiped.stillWatching == on) return
        _history.value = _history.value.map { if (it === swiped) it.copy(stillWatching = on) else it }
        if (_history.value.lastOrNull()?.let { key(it.card) } == cardKey) _canMarkStillWatching.value = !on
        send(swiped.card, TasteVerdict.SEEN, stillWatching = on)
        // From the summary, with Up Next already read behind it.
        if (_step.value == TasteStep.SUMMARY) enqueue { profileEvents.profileChanged() }
    }

    private fun send(card: TasteCard, verdict: TasteVerdict, stillWatching: Boolean?) {
        val request = TasteSwipe(
            providerId = card.providerId,
            titleType = if (card.titleType == TasteCard.TitleType.MOVIE) {
                TasteSwipe.TitleType.MOVIE
            } else {
                TasteSwipe.TitleType.TV_SERIES
            },
            verdict = verdict.api,
            genreIds = card.genreIds,
            stillWatching = stillWatching,
            title = card.title,
        )
        enqueue { retrying { repository.swipe(request) } }
    }

    /**
     * Three tries over about seven seconds: long enough for a tunnel or a
     * lift, short enough that the queue behind it does not stall for long.
     * Counted as unsaved if all three fail, which the deck says.
     */
    private suspend fun retrying(call: suspend () -> ApiResult<*>) {
        repeat(3) { attempt ->
            if (call() is ApiResult.Success) return
            if (attempt < 2) delay(if (attempt == 0) 2_000 else 5_000)
        }
        _unsaved.value += 1
    }

    fun undo() {
        val last = _history.value.lastOrNull() ?: return
        _history.value = _history.value.dropLast(1)
        _cards.value = listOf(last.card) + _cards.value
        seenKeys -= key(last.card)
        _lastAction.value = null
        _canMarkStillWatching.value = false
        enqueue { retrying { repository.undo(last.card.titleType, last.card.providerId) } }
    }

    /** Resolves a card to the catalogue's own title, for the details screen. */
    fun openDetails(card: TasteCard) {
        if (_openingDetails.value) return
        _openingDetails.value = true
        viewModelScope.launch {
            val type = if (card.titleType == TasteCard.TitleType.MOVIE) {
                TitleControllerApi.TitleTypeImportTitle.MOVIE
            } else {
                TitleControllerApi.TitleTypeImportTitle.TV_SERIES
            }
            when (val result = titles.importTitle(type, card.providerId)) {
                is ApiResult.Success -> {
                    // Only if the card is still on top: the deck is locked
                    // while this runs, but undo or "Done" are not.
                    if (_cards.value.firstOrNull()?.let(::key) == key(card)) {
                        _details.value = OpenDetails(result.value.id, key(card))
                    }
                }
                is ApiResult.Failure -> _failure.value = result
            }
            _openingDetails.value = false
        }
    }

    fun detailsShown() {
        _details.value = null
    }

    private fun refreshProfile() {
        viewModelScope.launch {
            queue?.join()
            val result = repository.profile()
            if (result is ApiResult.Success) _profile.value = result.value
        }
    }

    /** The deck is done: the summary, after the last swipes have landed. */
    fun showSummary() {
        _step.value = TasteStep.SUMMARY
        viewModelScope.launch {
            queue?.join()
            // Up Next reads itself again behind the summary, so that it is
            // there when the setup closes (#416).
            profileEvents.profileChanged()
            repository.finish()
            val result = repository.profile()
            if (result is ApiResult.Success) _profile.value = result.value
        }
    }

    fun close(skipped: Boolean) {
        profileEvents.filling(true)
        viewModelScope.launch {
            val arrived = try {
                // Screens that list the library reload: the deck just changed
                // it. Not before its last answers have arrived, or an empty
                // Up Next would stay empty; but not for long either, since
                // without a connection every answer takes its three tries.
                val arrived = withTimeoutOrNull(FILLING_MS) { queue?.join() } != null || queue == null
                profileEvents.profileChanged()
                // Lets them start, so that they go straight from waiting to
                // loading.
                yield()
                arrived
            } finally {
                profileEvents.filling(false)
            }
            if (!arrived) {
                queue?.join()
                profileEvents.profileChanged()
            }
            repository.finish()
        }
        // The consent form comes after a new account's setup (#418).
        analytics.logOnceConsented(if (skipped) UsageEvent.TASTE_SETUP_SKIPPED else UsageEvent.TASTE_SETUP_FINISHED)
        _open.value = false
    }

    private fun enqueue(work: suspend () -> Unit) {
        val previous = queue
        queue = viewModelScope.launch {
            previous?.join()
            work()
        }
    }

    fun key(card: TasteCard) = "${card.titleType.value}:${card.providerId}"

    private companion object {
        /** How long Home waits for the last answers before it shows what there is. */
        const val FILLING_MS = 5_000L
    }
}
