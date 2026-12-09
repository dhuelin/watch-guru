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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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

    data class Swiped(val card: TasteCard, val verdict: TasteVerdict)

    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open.asStateFlow()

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

    /** Opening a card's full details: the catalogue id once it has been resolved. */
    private val _detailsTitleId = MutableStateFlow<Long?>(null)
    val detailsTitleId: StateFlow<Long?> = _detailsTitleId.asStateFlow()

    val suggested = 30

    private var queue: Job? = null
    private val seenKeys = mutableSetOf<String>()

    /** After sign-in: a new account (never finished or skipped) gets the setup. */
    fun checkOnboarding() {
        viewModelScope.launch {
            val result = repository.profile()
            if (result is ApiResult.Success && result.value.onboardedAt == null && !_open.value) {
                start(fromProfile = false)
            }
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
        seenKeys.clear()
        _step.value = if (fromProfile) TasteStep.PICKS else TasteStep.WELCOME
        _open.value = true
        analytics.log(UsageEvent.TASTE_SETUP_STARTED)
        viewModelScope.launch {
            val result = repository.profile()
            if (result is ApiResult.Success) {
                _profile.value = result.value
                _kinds.value = TastePreferences.Kinds.entries.firstOrNull { it.value == result.value.kinds.value }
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
        viewModelScope.launch {
            repository.savePreferences(
                TastePreferences(genres = _genres.value.sortedBy { it.value }, kinds = _kinds.value),
            )
            _cards.value = emptyList()
            loadMoreIfNeeded()
        }
    }

    /** Keeps a few cards ahead so the deck never stalls on the network. */
    fun loadMoreIfNeeded() {
        if (_cards.value.size > 4 || _loading.value) return
        _loading.value = true
        viewModelScope.launch {
            // Waits for swipes still on their way, or the server would send
            // some of those titles again.
            queue?.join()
            when (val result = repository.deck(10)) {
                is ApiResult.Success -> {
                    _failure.value = null
                    val shown = _cards.value.map(::key).toSet()
                    _cards.value = _cards.value + result.value.filter { key(it) !in shown && key(it) !in seenKeys }
                }
                is ApiResult.Failure -> _failure.value = result
            }
            _loading.value = false
        }
    }

    fun swipe(verdict: TasteVerdict) {
        val card = _cards.value.firstOrNull() ?: return
        _cards.value = _cards.value.drop(1)
        _history.value = _history.value + Swiped(card, verdict)
        seenKeys += key(card)
        _lastAction.value = verdict
        val request = TasteSwipe(
            providerId = card.providerId,
            titleType = if (card.titleType == TasteCard.TitleType.MOVIE) {
                TasteSwipe.TitleType.MOVIE
            } else {
                TasteSwipe.TitleType.TV_SERIES
            },
            verdict = verdict.api,
            genreIds = card.genreIds,
            title = card.title,
        )
        val learnNow = _history.value.size % 5 == 0
        enqueue { repository.swipe(request) }
        if (learnNow) refreshProfile()
        loadMoreIfNeeded()
    }

    fun undo() {
        val last = _history.value.lastOrNull() ?: return
        _history.value = _history.value.dropLast(1)
        _cards.value = listOf(last.card) + _cards.value
        seenKeys -= key(last.card)
        _lastAction.value = null
        enqueue { repository.undo(last.card.titleType, last.card.providerId) }
    }

    /** Resolves a card to the catalogue's own title, for the details screen. */
    fun openDetails(card: TasteCard) {
        viewModelScope.launch {
            val type = if (card.titleType == TasteCard.TitleType.MOVIE) {
                TitleControllerApi.TitleTypeImportTitle.MOVIE
            } else {
                TitleControllerApi.TitleTypeImportTitle.TV_SERIES
            }
            when (val result = titles.importTitle(type, card.providerId)) {
                is ApiResult.Success -> _detailsTitleId.value = result.value.id
                is ApiResult.Failure -> _failure.value = result
            }
        }
    }

    fun detailsShown() {
        _detailsTitleId.value = null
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
            repository.finish()
            val result = repository.profile()
            if (result is ApiResult.Success) _profile.value = result.value
        }
    }

    fun close(skipped: Boolean) {
        viewModelScope.launch {
            queue?.join()
            repository.finish()
        }
        analytics.log(if (skipped) UsageEvent.TASTE_SETUP_SKIPPED else UsageEvent.TASTE_SETUP_FINISHED)
        _open.value = false
        // Screens that list the library reload: the deck just changed it.
        profileEvents.profileChanged()
    }

    private fun enqueue(work: suspend () -> Unit) {
        val previous = queue
        queue = viewModelScope.launch {
            previous?.join()
            work()
        }
    }

    private fun key(card: TasteCard) = "${card.titleType.value}:${card.providerId}"
}
