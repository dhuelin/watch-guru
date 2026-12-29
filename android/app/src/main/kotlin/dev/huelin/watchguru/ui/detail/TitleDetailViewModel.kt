package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.ReviewWatch
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.CastMemberResponse
import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.SeasonResponse
import dev.huelin.watchguru.api.models.SeasonsResponse
import dev.huelin.watchguru.api.models.TitleProgress
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.CastRepository
import dev.huelin.watchguru.data.MyServices
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.valueOrNull
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.navigation.Routes
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class TitleDetailViewModel @Inject constructor(
    private val repository: WatchGuruRepository,
    private val offline: OfflineRepository,
    private val services: MyServices,
    private val castRepository: CastRepository,
    private val profileEvents: ProfileEvents,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val titleId: Long = checkNotNull(savedStateHandle[Routes.ARG_TITLE_ID])

    private val _title = MutableStateFlow<UiState<TitleResponse>>(UiState.Loading)
    val title: StateFlow<UiState<TitleResponse>> = _title.asStateFlow()

    /** Null for films, and for series the user has not started. */
    private val _progress = MutableStateFlow<TitleProgress?>(null)
    val progress: StateFlow<TitleProgress?> = _progress.asStateFlow()

    private val _marking = MutableStateFlow(false)
    val marking: StateFlow<Boolean> = _marking.asStateFlow()

    /**
     * Whether new episodes of this series are announced, or null for no switch.
     *
     * Null for a film, and for a series whose settings could not be read: a
     * switch whose position is a guess is worse than no switch. Anything else
     * is true unless the user has said otherwise, because that is the server's
     * default -- it keeps a row only for a series somebody has muted.
     *
     * This screen is the only place a series can be muted. The settings screen
     * lists the rows the server holds, and an un-muted series has no row to
     * list, so it can only ever undo what is done here.
     */
    /**
     * The services the user says they pay for, straight through from
     * [MyServices] so this screen re-orders the moment the picker is closed.
     */
    val myServices: StateFlow<Set<Long>> get() = services.selected

    private val _notifyNewEpisodes = MutableStateFlow<Boolean?>(null)
    val notifyNewEpisodes: StateFlow<Boolean?> = _notifyNewEpisodes.asStateFlow()

    /** What happened to the last film viewing logged here, if any. */
    private val _filmLog = MutableStateFlow<FilmLog?>(null)
    val filmLog: StateFlow<FilmLog?> = _filmLog.asStateFlow()

    /**
     * The episode just marked with the big button, for the sheet that follows
     * it. Null when no sheet should show.
     */
    private val _loggedEpisode = MutableStateFlow<LoggedEpisode?>(null)
    val loggedEpisode: StateFlow<LoggedEpisode?> = _loggedEpisode.asStateFlow()

    /**
     * The offer to fill in the gap before an episode just ticked, or null.
     *
     * Set when someone marks an episode with unwatched ones before it: most
     * often they started tracking mid-series and saw the rest elsewhere. An
     * offer rather than a silent sweep, because skipping episodes on purpose
     * is real too (a filler arc, a recap).
     */
    private val _catchUpOffer = MutableStateFlow<CatchUpOffer?>(null)
    val catchUpOffer: StateFlow<CatchUpOffer?> = _catchUpOffer.asStateFlow()

    /** The main cast; empty until read, and when it could not be. */
    private val _cast = MutableStateFlow<List<CastMemberResponse>>(emptyList())
    val cast: StateFlow<List<CastMemberResponse>> = _cast.asStateFlow()

    /** Null for films, which have no seasons. */
    private val _seasons = MutableStateFlow<SeasonsResponse?>(null)
    val seasons: StateFlow<SeasonsResponse?> = _seasons.asStateFlow()

    /** Which season's episodes are shown. Defaults to the one holding the next episode. */
    private val _selectedSeason = MutableStateFlow<Int?>(null)
    val selectedSeason: StateFlow<Int?> = _selectedSeason.asStateFlow()

    /**
     * The load in flight, so a newer one can cancel it.
     *
     * Without this, a reload started by a region change races the load already
     * running: the older request can answer last and put the previous
     * country's offers back on screen, which is the exact bug the reload
     * exists to fix.
     */
    private var loading: Job? = null

    init {
        load()
        // Once per screen, beside the title rather than after it: the cast
        // does not depend on the region, and the screen is complete without it.
        viewModelScope.launch { castRepository.cast(titleId).valueOrNull()?.let { _cast.value = it.distinctBy { m -> m.personId } } }

        // Offers are per country and are loaded once. This screen stays on the
        // back stack while the user changes their region in Profile, so
        // without this they would come back to the offers for the country they
        // just left. drop(1) because the first value is the state at
        // subscription, not a change -- and a change that happened before this
        // screen existed is already in the load above.
        viewModelScope.launch {
            profileEvents.changes.drop(1).collect { load() }
        }
    }

    fun load() {
        loading?.cancel()
        loading = viewModelScope.launch {
            _title.value = when (val result = repository.title(titleId)) {
                is ApiResult.Success -> UiState.Content(result.value)
                is ApiResult.Failure -> UiState.Error(result)
            }
            refreshProgress()
            refreshSeasons()
            refreshNotification()
        }
    }

    /**
     * Reads this series' notification setting.
     *
     * One extra request, and only for a series: a film has no next episode to
     * be told about. The setting is not on the title response because it is a
     * property of the user, not the title, and adding it there would put a
     * per-user field on an otherwise cacheable shared resource.
     */
    private suspend fun refreshNotification() {
        val title = _title.value.contentOrNull() ?: return
        if (title.titleType != TitleResponse.TitleType.TV_SERIES) return

        _notifyNewEpisodes.value = when (val result = repository.notificationSettings()) {
            // Absent means un-muted, which is the default: the server keeps a
            // row only for a series the user has turned off.
            is ApiResult.Success ->
                result.value.series.firstOrNull { it.titleId == titleId }?.newEpisodes ?: true
            is ApiResult.Failure -> null
        }
    }

    /** Mutes or un-mutes new-episode notifications for this series. */
    fun setNotifyNewEpisodes(on: Boolean) {
        val previous = _notifyNewEpisodes.value
        viewModelScope.launch {
            when (val result = repository.setSeriesNotification(titleId, on)) {
                is ApiResult.Success -> _notifyNewEpisodes.value =
                    result.value.series.firstOrNull { it.titleId == titleId }?.newEpisodes ?: true
                // Put it back rather than leaving a switch that says something
                // the server does not.
                is ApiResult.Failure -> _notifyNewEpisodes.value = previous
            }
        }
    }

    fun selectSeason(seasonNumber: Int) {
        _selectedSeason.value = seasonNumber
    }

    /** Marks or unmarks one episode. */
    fun toggleEpisode(episodeId: Long, currentlyWatched: Boolean, offerCatchUp: Boolean = true) {
        if (_marking.value) return
        viewModelScope.launch {
            _marking.value = true
            // Any earlier offer goes now: its button could not act while busy.
            _catchUpOffer.value = null
            var offer: CatchUpOffer? = null
            val result = if (currentlyWatched) {
                offline.unmarkEpisode(episodeId, counted = true)
            } else {
                // Counted before the write, from the list on screen: a queued
                // mark has no fresh list to count from afterwards.
                val episode = _seasons.value?.seasons.orEmpty()
                    .flatMap { it.episodes }
                    .firstOrNull { it.id == episodeId }
                val earlier = episode?.let { earlierUnwatched(it, _seasons.value?.seasons.orEmpty()) } ?: 0
                offline.markEpisodeWatched(episodeId, titleId, UsageEvent.EpisodeSource.DETAILS).also { written ->
                    offer = if (written !is OfflineRepository.Written.Failed && episode != null && earlier > 0) {
                        CatchUpOffer(episodeId = episode.id, code = episode.code, earlier = earlier)
                    } else {
                        null
                    }
                }
            }
            // Sent refreshes from the server. Queued does not: there is no
            // network to refresh from, and the local state already reflects
            // what the user asked for.
            if (result is OfflineRepository.Written.Sent) {
                libraryChanged()
                refreshProgress()
                refreshSeasons()
                refreshEntry()
            }
            // Only now, with the write finished: offered any earlier, a quick
            // tap on it would find the screen still busy and mark nothing.
            // Not from the episode sheet: the snackbar would sit hidden under it.
            if (!currentlyWatched && offerCatchUp) _catchUpOffer.value = offer
            _marking.value = false
        }
    }

    /**
     * Marks everything up to and including one episode.
     *
     * The action people reach for when logging a series they finished years
     * ago. One request, and idempotent on the server, so a mis-tap costs
     * nothing.
     */
    fun markUpTo(episodeId: Long) {
        if (_marking.value) return
        // Whatever gap the offer was about, this fills it or moves it.
        _catchUpOffer.value = null
        viewModelScope.launch {
            _marking.value = true
            if (offline.markWatchedUpTo(episodeId, titleId) is OfflineRepository.Written.Sent) {
                libraryChanged()
                refreshProgress()
                refreshSeasons()
                refreshEntry()
            }
            _marking.value = false
        }
    }

    /**
     * Marks every aired episode of one season, and no other season.
     *
     * For someone who watched a season elsewhere, or binged it before logging.
     * Earlier seasons are left alone, but if they have gaps the same offer as
     * after ticking one episode follows, counted from the season's first
     * episode.
     */
    fun markSeason(seasonNumber: Int) {
        if (_marking.value) return
        val all = _seasons.value?.seasons.orEmpty()
        val season = all.firstOrNull { it.seasonNumber == seasonNumber } ?: return
        if (season.episodes.none { it.aired && !it.watched }) return
        _catchUpOffer.value = null
        viewModelScope.launch {
            _marking.value = true
            val first = season.episodes.filter { it.aired }.minByOrNull { it.episodeNumber }
            val earlier = first?.let { earlierUnwatched(it, all) } ?: 0
            val written = offline.markSeasonWatched(titleId, seasonNumber)
            if (written is OfflineRepository.Written.Sent) {
                libraryChanged()
                refreshProgress()
                refreshSeasons()
                refreshEntry()
            }
            if (written !is OfflineRepository.Written.Failed && first != null && earlier > 0) {
                _catchUpOffer.value = CatchUpOffer(episodeId = first.id, code = first.code, earlier = earlier)
            }
            _marking.value = false
        }
    }

    /** Takes up the offer: marks everything before the episode just ticked. */
    fun acceptCatchUp(offer: CatchUpOffer) {
        if (_catchUpOffer.value == offer) _catchUpOffer.value = null
        markUpTo(offer.episodeId)
    }

    /** Lets the offer go, unless a newer one has already replaced it. */
    fun dismissCatchUp(offer: CatchUpOffer) {
        if (_catchUpOffer.value == offer) _catchUpOffer.value = null
    }

    /**
     * Records a film as watched, on the day the user names.
     *
     * The only way a film reaches the history: there is no episode to mark. A
     * date rather than an instant, with the current time of day attached, so
     * "I saw this last Tuesday" is expressible without asking anyone what time
     * it was. Today is a date like any other here.
     *
     * The outcome is reported as it happened -- sent, or queued for later --
     * because on a train the honest answer is the second one and a screen that
     * says "watched" either way is lying about where the record is.
     */
    fun logFilmWatched(on: LocalDate) {
        if (_marking.value) return
        viewModelScope.launch {
            _marking.value = true
            val watchedAt = on.atTime(LocalTime.now()).atZone(ZoneId.systemDefault()).toInstant()
            _filmLog.value = when (val written = offline.logFilmWatched(titleId, watchedAt)) {
                is OfflineRepository.Written.Sent -> FilmLog.Logged(on)
                is OfflineRepository.Written.Queued -> FilmLog.Queued(on)
                is OfflineRepository.Written.Failed -> FilmLog.Failed(written.failure)
            }
            // The server moved the library entry to Completed with this
            // viewing; re-read it so the status row says so now, not on the
            // next visit.
            if (_filmLog.value is FilmLog.Logged) {
                libraryChanged()
                load()
            }
            _marking.value = false
        }
    }

    /**
     * Adds this title to the library.
     *
     * Reloads afterwards rather than guessing the entry: the server assigns the
     * item id everything else on this screen needs, and inventing one locally
     * would give the rating control something to write to that does not exist.
     */
    fun addToLibrary(title: TitleResponse) {
        if (_marking.value) return
        viewModelScope.launch {
            _marking.value = true
            val request = AddToWatchlist(
                providerId = title.providerId,
                titleType = AddToWatchlist.TitleType.valueOf(title.titleType.value),
            )
            if (offline.addToLibrary(request, UsageEvent.AddSource.DETAILS) !is OfflineRepository.Written.Failed) {
                libraryChanged()
                load()
            }
            _marking.value = false
        }
    }

    fun setStatus(itemId: Long, status: UpdateWatchlistItem.Status) {
        updateEntry(itemId, UpdateWatchlistItem(status = status))
    }

    /**
     * Records what the user thought of it, out of ten.
     *
     * Ten rather than five stars because that is the scale the column has held
     * since the first migration, and the one both the TMDB and IMDb figures
     * beside it are on -- three scales on one screen is two too many.
     *
     * @param rating 1 to 10, or null to remove the rating
     */
    fun setRating(itemId: Long, rating: Int?) {
        updateEntry(itemId, ratingUpdate(rating))
    }

    fun removeFromLibrary(itemId: Long) {
        if (_marking.value) return
        viewModelScope.launch {
            _marking.value = true
            val shown = (_title.value as? UiState.Content)?.value
            val written = offline.removeFromLibrary(
                itemId,
                UsageEvent.MediaType.of(shown?.titleType?.value),
                wasOnWatchlist = shown?.library?.status?.value == "WATCHLIST",
            )
            if (written !is OfflineRepository.Written.Failed) {
                libraryChanged()
                load()
            }
            _marking.value = false
        }
    }

    private fun updateEntry(itemId: Long, update: UpdateWatchlistItem) {
        if (_marking.value) return
        viewModelScope.launch {
            _marking.value = true
            val type = (_title.value as? UiState.Content)?.value?.let { UsageEvent.MediaType.of(it.titleType.value) }
            val written = offline.updateLibraryItem(itemId, update, type, UsageEvent.AddSource.DETAILS)
            if (written !is OfflineRepository.Written.Failed) {
                libraryChanged()
                load()
            }
            _marking.value = false
        }
    }

    /** Dismisses the confirmation, so it does not outlive the moment. */
    fun clearFilmLog() {
        _filmLog.value = null
    }

    private suspend fun refreshSeasons() {
        _seasons.value = when (val result = repository.seasons(titleId)) {
            is ApiResult.Success -> result.value.also { response ->
                if (_selectedSeason.value == null) {
                    // Open the season holding the next episode, so the thing
                    // the user came to do is already on screen.
                    val next = _progress.value?.nextEpisodeId
                    _selectedSeason.value = response.seasons
                        .firstOrNull { season -> season.episodes.any { it.id == next } }
                        ?.seasonNumber
                        ?: response.seasons.firstOrNull { it.seasonNumber > 0 }?.seasonNumber
                }
            }
            is ApiResult.Failure -> null
        }
    }

    /**
     * Records the next unwatched episode as watched.
     *
     * This is the interaction the product is judged on, so it has to feel
     * certain: the button reports itself busy immediately and progress is
     * re-read from the server afterwards rather than guessed at, because the
     * server owns what "next" means and the two must not disagree.
     */
    fun markNextEpisodeWatched() {
        val progress = _progress.value ?: return
        val next = progress.nextEpisodeId ?: return
        if (_marking.value) return
        _catchUpOffer.value = null

        viewModelScope.launch {
            _marking.value = true
            // Read before the mark: afterwards progress points at the episode
            // after this one.
            val code = progress.nextEpisodeCode
            val name = progress.nextEpisodeName
            val written = offline.markEpisodeWatched(next, titleId, UsageEvent.EpisodeSource.DETAILS)
            // Busy until progress has moved on: before that the big button
            // still names the episode just logged, and a second tap would log
            // it twice. The rating on the sheet has its own busy state, so it
            // answers throughout.
            if (written is OfflineRepository.Written.Failed) {
                _marking.value = false
                return@launch
            }

            // The sheet opens as soon as the mark is in, and holds its own
            // copy of the title's name and rating: the screen behind it
            // reloads after a rating, and a reload that fails offline must not
            // take the sheet with it. From the sheet's last copy when one is
            // open, so a failed reload in between cannot blank it on Next.
            val previous = _loggedEpisode.value
            val title = _title.value.contentOrNull()
            val sent = written is OfflineRepository.Written.Sent
            _loggedEpisode.value = LoggedEpisode(
                episodeId = next,
                code = code,
                name = name,
                titleName = previous?.titleName ?: title?.primaryTitle.orEmpty(),
                watchedAt = LocalTime.now(),
                queued = !sent,
                // Kept until the new figure arrives, so the line does not blink.
                streak = previous?.streak,
            )
            // What was said about the episode before this one goes to the
            // server in the background: Next must not wait on it.
            previous?.let { saveReview(it) }
            if (!sent) {
                _marking.value = false
                return@launch
            }

            libraryChanged()
            refreshProgress()
            val after = _progress.value
            _loggedEpisode.update { logged ->
                logged?.copy(
                    next = after?.nextEpisodeCode?.let { LoggedEpisode.Next(it, after.nextEpisodeName) },
                )
            }
            _marking.value = false
            // The episode list as well: its row and its season's "5 of 6"
            // went stale otherwise, beside a progress bar that had moved on.
            refreshSeasons()
            // Before the streak: the status row should not wait on statistics.
            refreshEntry()
            streak()?.let { streak -> _loggedEpisode.update { it?.copy(streak = streak) } }
        }
    }

    /** Whether reviews are being sent; one write at a time, on the main thread. */
    private var sendingReviews = false

    /** Sheets that closed or moved on with a review the server may not have. */
    private val closedReviews = ArrayDeque<LoggedEpisode>()

    /** Changes what the open sheet says about the episode, without sending it. */
    fun editReview(change: (LoggedEpisode.Review) -> LoggedEpisode.Review) {
        _loggedEpisode.update { it?.copy(review = change(it.review)) }
    }

    /** Sends what the open sheet says about its episode, if anything changed. */
    fun saveReview() {
        _loggedEpisode.value?.let { saveReview(it) }
    }

    /**
     * Sends rating, mood and note together for the latest viewing of the
     * episode. Returns at once.
     *
     * For the open sheet, what is sent is whatever it says when the write
     * goes out, and the loop goes round again until the server has the
     * latest, so a quick change and change back cannot leave the first on
     * the server. A sheet that has closed is sent from its last snapshot.
     * Writes go one at a time, in order; repeating one is harmless.
     */
    private fun saveReview(logged: LoggedEpisode) {
        if (_loggedEpisode.value?.sameViewing(logged) != true) closedReviews.addLast(logged)
        if (sendingReviews) return
        sendingReviews = true
        viewModelScope.launch {
            try {
                sendReviews()
            } finally {
                sendingReviews = false
            }
        }
    }

    private suspend fun sendReviews() {
        while (true) {
            val closed = closedReviews.firstOrNull()
            val target = closed ?: _loggedEpisode.value ?: return
            val review = target.review
            if (target.queued || review.sameContentAs(target.savedReview)) {
                if (closed != null) {
                    closedReviews.removeFirst()
                    continue
                }
                return
            }
            val result = repository.reviewEpisodeWatch(
                target.episodeId,
                ReviewWatch(rating = review.rating, mood = review.mood, note = review.trimmedNote),
            )
            val saved = result is ApiResult.Success
            if (closed != null) {
                // Nowhere left to show a failure; the viewing itself is logged.
                closedReviews.removeFirst()
                continue
            }
            val open = _loggedEpisode.value
            if (open == null || !open.sameViewing(target)) continue
            if (saved) {
                _loggedEpisode.update { it?.copy(savedReview = review, reviewFailed = false) }
            } else {
                _loggedEpisode.update { it?.copy(reviewFailed = true) }
                return
            }
        }
    }

    /** Closes the sheet after a mark, sending what it still holds (typically a note). */
    fun dismissLoggedEpisode() {
        val closing = _loggedEpisode.value ?: return
        _loggedEpisode.value = null
        saveReview(closing)
    }

    /**
     * The streak the sheet congratulates, or null when it could not be read.
     *
     * Streaks are whole-history whatever the period, so the smallest one is
     * asked for: the figure wanted here is the same, for less work.
     */
    private suspend fun streak(): LoggedEpisode.Streak? =
        when (val result = repository.stats(1, WatchHistoryControllerApi.PeriodGetStats.MONTH)) {
            is ApiResult.Success -> LoggedEpisode.Streak(
                current = result.value.currentStreakDays,
                longest = result.value.longestStreakDays,
            )
            is ApiResult.Failure -> null
        }

    private suspend fun refreshProgress() {
        // A film has no episode progress, and the endpoint says so with a 404
        // rather than an error worth showing anyone.
        _progress.value = when (val result = repository.progress(titleId)) {
            is ApiResult.Success -> result.value
            is ApiResult.Failure -> null
        }
    }

    /**
     * Tells the Library and Up Next behind this screen that what they show
     * has changed. They keep their rows while this screen is open and the
     * Library has no reload of its own on return, so without this a series
     * just added, finished or removed here kept its old row there until a
     * pull to refresh.
     */
    private fun libraryChanged() = profileEvents.watchesChanged()

    /**
     * Re-reads the title for its library entry after episodes were marked
     * (#407). The server moves a series between Watchlist, Watching and
     * Watched as episodes are ticked, and from #487 adds it to the library
     * with its first mark; without this the screen went on offering "Add to
     * library" above "1 of 10 episodes".
     *
     * Quiet: a read that fails leaves the screen as it is. And only if
     * nothing else wrote the title meanwhile: a status change, a rating or a
     * removal made while this was in flight reloads the title itself, and
     * this answer would be the older of the two.
     */
    private suspend fun refreshEntry() {
        val shown = _title.value.contentOrNull() ?: return
        if (!entryMayHaveMoved(shown.library?.status, _progress.value)) return
        val result = repository.title(titleId)
        if (result is ApiResult.Success && _title.value.contentOrNull() === shown) {
            _title.value = UiState.Content(result.value)
        }
    }

    /** An episode just ticked, and how many before it are still unwatched. */
    data class CatchUpOffer(val episodeId: Long, val code: String, val earlier: Int)

    companion object {
        /**
         * Whether marking episodes can have changed the library entry. Not
         * for a series being watched with episodes both ticked and left: that
         * is Watching before and after, and ticking through a season should
         * not cost a request per episode to learn it.
         */
        fun entryMayHaveMoved(status: LibraryEntry.Status?, progress: TitleProgress?): Boolean {
            if (status != LibraryEntry.Status.WATCHING || progress == null) return true
            return progress.nextEpisodeId == null || progress.watchedEpisodes == 0
        }

        /**
         * How many aired, unwatched episodes of the main run come before this one.
         *
         * The same set "mark all up to here" fills on the server: specials are
         * left out, both as the episode ticked and among those before it, and
         * order is season then episode number rather than air date.
         */
        fun earlierUnwatched(episode: EpisodeResponse, seasons: List<SeasonResponse>): Int {
            if (episode.seasonNumber <= 0) return 0
            return seasons
                .filter { it.seasonNumber > 0 }
                .flatMap { it.episodes }
                .count { other ->
                    other.aired && !other.watched &&
                        (other.seasonNumber < episode.seasonNumber ||
                            (other.seasonNumber == episode.seasonNumber && other.episodeNumber < episode.episodeNumber))
                }
        }
    }

    /** The outcome of logging a film, as it actually went. */
    sealed interface FilmLog {

        /** The server has it. */
        data class Logged(val on: LocalDate) : FilmLog

        /** Stored locally; it will be sent when there is a network. */
        data class Queued(val on: LocalDate) : FilmLog

        /** The server refused it, and the user needs to know. */
        data class Failed(val failure: ApiResult.Failure) : FilmLog
    }

    /**
     * One episode just logged, as the sheet after the big button shows it.
     *
     * A snapshot rather than a view of the screen behind it, so the sheet
     * stays whole whatever that screen is doing.
     */
    data class LoggedEpisode(
        val episodeId: Long,
        val code: String?,
        val name: String?,
        val titleName: String,
        val watchedAt: LocalTime,
        /** Stored on the device, waiting for a network. */
        val queued: Boolean,
        /** The episode after this one, once the server has said what it is. */
        val next: Next? = null,
        val streak: Streak? = null,
        /** What the sheet shows, and what the server last accepted. */
        val review: Review = Review(),
        val savedReview: Review = Review(),
        val reviewFailed: Boolean = false,
    ) {
        fun sameViewing(other: LoggedEpisode) = episodeId == other.episodeId && watchedAt == other.watchedAt

        /** What the person thought of the episode: 1 to 10, one mood, a short note. */
        data class Review(
            val rating: Int? = null,
            val mood: ReviewWatch.Mood? = null,
            val note: String = "",
        ) {
            /** The note as sent: trimmed, null when empty. */
            val trimmedNote: String? get() = note.trim().take(MAX_NOTE).ifEmpty { null }

            /** Whether the server would store the same thing for both. */
            fun sameContentAs(other: Review): Boolean =
                rating == other.rating && mood == other.mood && trimmedNote == other.trimmedNote
        }

        data class Next(val code: String, val name: String?)
        data class Streak(val current: Int, val longest: Int)
    }
}

/** The server's limit on a note. */
internal const val MAX_NOTE = 500

/**
 * Null becomes `clearRating` rather than a null rating: the client leaves null
 * fields out of the body, and the server reads a missing rating as "unchanged".
 */
internal fun ratingUpdate(rating: Int?): UpdateWatchlistItem =
    if (rating == null) {
        UpdateWatchlistItem(clearRating = true)
    } else {
        UpdateWatchlistItem(rating = rating.toBigDecimal())
    }
