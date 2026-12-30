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
import dev.huelin.watchguru.data.offline.PendingMutation
import dev.huelin.watchguru.api.models.NotificationSettingsResponse
import dev.huelin.watchguru.data.reachesAndroid
import dev.huelin.watchguru.data.review.ReviewPrompt
import dev.huelin.watchguru.data.valueOrNull
import dev.huelin.watchguru.ui.components.Refused
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.navigation.Routes
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.reflect.KClass
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

    /** The episode a notification was about (#422), open when the screen opens. */
    val linkedEpisodeId: Long? = savedStateHandle.get<Long>(Routes.ARG_EPISODE_ID)?.takeIf { it > 0 }

    private val _title = MutableStateFlow<UiState<TitleResponse>>(UiState.Loading)
    val title: StateFlow<UiState<TitleResponse>> = _title.asStateFlow()

    /** Null for films, and for series the user has not started. */
    private val _progress = MutableStateFlow<TitleProgress?>(null)
    val progress: StateFlow<TitleProgress?> = _progress.asStateFlow()

    /**
     * Whether the next episode or a film is being logged: the two where a
     * second tap would record a second viewing. Nothing else on the screen
     * waits for it (#414).
     */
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
    /** Null while there is no bell to show: see [refreshNotification]. */
    val notifyNewEpisodes: StateFlow<Boolean?> = _notifyNewEpisodes.asStateFlow()

    /**
     * New each time this film is rated 4 stars or more, and null after any
     * other rating: a moment to ask for a rating of the app (#430).
     */
    private val _filmRatedHigh = MutableStateFlow<Any?>(null)
    val filmRatedHigh: StateFlow<Any?> = _filmRatedHigh.asStateFlow()

    /** The newest rating given here: an answer to an older one is no moment. */
    private var newestRating = Any()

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

    /**
     * Several episodes just marked with one tap, for the Undo that follows
     * (#415). Null when there is nothing to take back, and when the catch-up
     * offer has the snackbar: "Mark season unwatched" is on screen then.
     */
    private val _marked = MutableStateFlow<Marked?>(null)
    val marked: StateFlow<Marked?> = _marked.asStateFlow()

    /** The main cast; empty until read, and when it could not be. */
    private val _cast = MutableStateFlow<List<CastMemberResponse>>(emptyList())
    val cast: StateFlow<List<CastMemberResponse>> = _cast.asStateFlow()

    /** Null for films, which have no seasons. */
    private val _seasons = MutableStateFlow<SeasonsResponse?>(null)
    val seasons: StateFlow<SeasonsResponse?> = _seasons.asStateFlow()

    /** Which season's episodes are shown. Defaults to the one holding the next episode. */
    private val _selectedSeason = MutableStateFlow<Int?>(null)
    val selectedSeason: StateFlow<Int?> = _selectedSeason.asStateFlow()

    /** Whether the title is on its way into the library, without an entry yet. */
    private val _adding = MutableStateFlow(Adding.NO)
    val adding: StateFlow<Adding> = _adding.asStateFlow()

    enum class Adding {
        NO,

        /** With the server; its entry is a moment away. */
        SENDING,

        /** Kept on the device until there is a connection. */
        WAITING,
    }

    /** What the server refused, until the user has been told. */
    private val _refused = MutableStateFlow<Refused?>(null)
    val refused: StateFlow<Refused?> = _refused.asStateFlow()

    /** A series the first mark put in the library, until the user has been told. */
    private val _added = MutableStateFlow<Added?>(null)
    val added: StateFlow<Added?> = _added.asStateFlow()

    // What is on screen is always these three, in this order (#413, #414):
    // what the server said last, the changes made since that it does not
    // reflect, and the changes on their way. So a change shows with the tap,
    // one that is refused takes only itself back, and one that has to wait
    // for a connection stays. Only touched on the main thread.

    /** What the server said last; null until it has said anything. */
    private var said: TitlePage? = null

    /** Changes sent or kept for later since [said] was asked for. */
    private var kept: List<TitleChange> = emptyList()

    /** Changes made and not settled yet, in the order they were made. */
    private val underway = mutableListOf<TitleChange>()

    /** Whether something shown here waits in the queue. */
    private var waits = false

    /** Whether the screens behind this one show something older. */
    private var untold = false

    /**
     * The read in flight, so a newer one can cancel it.
     *
     * Without this, a reload started by a region change races the load already
     * running: the older request can answer last and put the previous
     * country's offers back on screen, which is the exact bug the reload
     * exists to fix.
     */
    private var reading: Job? = null

    /** What [reading] reads. */
    private var inHand = Read.NOTHING

    /** How much has to be read again; kept until a read has worked. */
    private var owed = Read.NOTHING

    /** Whether the queue sent something of this title during [reading]. */
    private var overtaken = false

    /** Whether the connection came back during [reading]. */
    private var onceMore = false

    /** How often a status and a rating have been accepted, by kind. */
    private val choices = mutableMapOf<KClass<out TitleChange>, Int>()

    private enum class Read { NOTHING, WATCHED, EVERYTHING }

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

        // What waited has been sent, or given up: the server's word again.
        // Only what is about this title: a change to another one that keeps
        // failing says nothing about this screen.
        viewModelScope.launch {
            offline.pending.collect { if (waits && said?.changesIn(offline.waiting()).isNullOrEmpty()) load() }
        }
    }

    fun load() = read(Read.EVERYTHING)

    /**
     * The app is back in front, or the connection is back: whatever could not
     * be read before is read now.
     *
     * Without this, a title whose reload was lost in a tunnel stayed on what
     * the app had worked out for itself until the screen was left.
     */
    fun makeUpForReads() {
        when {
            owed != Read.NOTHING -> read(owed)
            // Begun before the connection was back: it may still fail.
            inHand != Read.NOTHING -> onceMore = true
        }
    }

    /**
     * Reads what the server has, once every change made here is settled: an
     * answer from before one of them would only have to be read again.
     */
    private fun read(what: Read) {
        if (underway.isNotEmpty()) {
            owed = maxOf(owed, what)
            return
        }
        reading?.cancel()
        // With what the cancelled one was reading, if it had not finished.
        val now = maxOf(owed, what, inHand)
        inHand = now
        owed = Read.NOTHING
        reading = viewModelScope.launch {
            overtaken = false
            onceMore = false
            val done = if (said == null) readFirst() else readAgain(now == Read.EVERYTHING)
            if (!done) owed = maxOf(owed, now)
            inHand = Read.NOTHING
            when {
                !done && onceMore -> read(owed)
                // While more waits here, the end of the queue brings it.
                done && overtaken && !waits -> read(Read.EVERYTHING)
            }
        }
    }

    /** The first read, shown piece by piece as it arrives. */
    private suspend fun readFirst(): Boolean = coroutineScope {
        val waiting = offline.waiting()
        val title = when (val result = repository.title(titleId)) {
            is ApiResult.Success -> result.value
            is ApiResult.Failure -> {
                _title.value = UiState.Error(result)
                return@coroutineScope false
            }
        }
        take(TitlePage(title), waiting, made = kept.size)
        // A film has neither episodes nor a next one to be told about.
        if (!title.isSeries) return@coroutineScope true
        // All three at once: none needs another's answer.
        launch { refreshNotification() }
        val readingSeasons = async { repository.seasons(titleId).valueOrNull() }
        val progress = repository.progress(titleId).valueOrNull()
        take(TitlePage(title, progress), waiting, made = 0)
        val seasons = readingSeasons.await()
        take(TitlePage(title, progress, seasons), waiting, made = 0)
        progress != null && seasons != null
    }

    /**
     * Reads the screen again, all of it at once or not at all.
     *
     * A read that fails leaves the screen as it is (#413): what is on it is
     * the best anybody has, and an error page in its place took away the very
     * change the user had just made.
     *
     * @param everything also the title itself, with its offers. Otherwise
     *   that only when the episodes may have moved the library entry (#407):
     *   the server moves a series between Watchlist, Watching and Watched as
     *   episodes are ticked, and adds it to the library with its first mark
     *   (#487).
     */
    private suspend fun readAgain(everything: Boolean): Boolean {
        val before = said ?: return false
        val waiting = offline.waiting()
        val made = kept.size
        var title = before.title
        if (everything) title = repository.title(titleId).valueOrNull() ?: return false
        if (!title.isSeries) {
            take(TitlePage(title), waiting, made)
            return true
        }
        val (progress, seasons) = coroutineScope {
            val readingSeasons = async { repository.seasons(titleId).valueOrNull() }
            repository.progress(titleId).valueOrNull() to readingSeasons.await()
        }
        if (progress == null || seasons == null) return false
        if (!everything && entryMayHaveMoved(title.library?.status, progress)) {
            title = repository.title(titleId).valueOrNull() ?: title
        }
        take(TitlePage(title, progress, seasons), waiting, made)
        if (everything) refreshNotification()
        return true
    }

    /**
     * Takes over what the server said.
     *
     * @param waiting what the queue held when it was asked. It may have been
     *   sent meanwhile, too late for this answer or not: it is laid over it,
     *   and the server asked once more.
     * @param made how many of [kept] had been settled when it was asked: the
     *   answer knows those, unless they wait in the queue.
     */
    private fun take(page: TitlePage, waiting: List<PendingMutation>, made: Int) {
        val still = offline.waiting()
        // By what they say, not by id: the queue uses an id again once it
        // has been empty.
        val queued = page.changesIn((waiting + still).distinct())
        val here = page.changesIn(still)
        waits = here.isNotEmpty()
        if (page.changesIn(waiting).any { it !in here }) overtaken = true
        said = page
        kept = queued + kept.drop(made)
        show()
        // The sheet offers the episode after its own; the server decides
        // which one that is.
        _loggedEpisode.update { it?.copy(next = nextOnSheet(), milestone = milestoneAfter(it.episodeId)) }
    }

    private fun milestoneAfter(episodeId: Long): Milestone? =
        _seasons.value?.let {
            Milestone.after(episodeId, it.seasons, _title.value.contentOrNull()?.productionStatus, LocalDate.now())
        }

    private fun nextOnSheet(): LoggedEpisode.Next? =
        _progress.value?.let { after -> after.nextEpisodeCode?.let { LoggedEpisode.Next(it, after.nextEpisodeName) } }

    /** Puts what is known on screen. */
    private fun show() {
        val page = said?.with(kept)?.with(underway) ?: return
        _title.value = UiState.Content(page.title)
        _progress.value = page.progress
        _seasons.value = page.seasons
        _adding.value = when {
            !page.added -> Adding.NO
            waits -> Adding.WAITING
            else -> Adding.SENDING
        }
        if (_selectedSeason.value == null && page.seasons != null) {
            // Open the season holding the next episode, so the thing the
            // user came to do is already on screen.
            val seasons = page.seasons.seasons
            _selectedSeason.value = seasons
                .firstOrNull { season -> season.episodes.any { it.id == page.progress?.nextEpisodeId } }
                ?.seasonNumber
                ?: seasons.firstOrNull { it.seasonNumber > 0 }?.seasonNumber
        }
    }

    /**
     * Makes a change: on screen with the tap, then on the server.
     *
     * Changes may overlap, so a run of episodes can be ticked as fast as
     * somebody can tap (#414); [OfflineRepository] sends them one at a time,
     * in the order they were made.
     *
     * @param episode the episode it is about, for the message if it is refused
     * @param owes what to read once the server has it
     * @param retry does the same again, if it is still to be done
     */
    private suspend fun make(
        change: TitleChange,
        owes: Read,
        episode: String? = null,
        retry: () -> Unit,
        write: suspend () -> OfflineRepository.Written,
    ): OfflineRepository.Written {
        underway += change
        show()
        val written = write()
        // The first, which is this one: they are settled in order.
        underway.remove(change)
        val kind = change::class
        if (written !is OfflineRepository.Written.Failed && (change is TitleChange.Status || change is TitleChange.Rating)) {
            choices[kind] = (choices[kind] ?: 0) + 1
        }
        when (written) {
            OfflineRepository.Written.Sent -> kept = kept + change
            OfflineRepository.Written.Queued -> {
                kept = kept + change
                // Unless the queue has been sent in the meantime.
                waits = said?.changesIn(offline.waiting()).orEmpty().isNotEmpty()
            }
            is OfflineRepository.Written.Failed -> {
                val choice = choices[kind]
                // Not over what the user has chosen instead meanwhile.
                refuse(Refused(episode) { if (choices[kind] == choice) retry() })
            }
        }
        show()
        if (written !is OfflineRepository.Written.Failed) untold = true
        // Once for a run of ticks: each time reloads Up Next and the Library.
        if (untold && underway.isEmpty()) libraryChanged()
        // After a refusal too: a server that failed half-way may have taken
        // the change all the same. Not for one that waits: it is read once
        // the queue has been sent.
        if (written != OfflineRepository.Written.Queued || !waits) read(owes) else makeUpForReads()
        return written
    }

    private fun refuse(refused: Refused) {
        _refused.value = refused.after(_refused.value)
    }

    /** The user has been told. */
    fun refusalShown(refused: Refused) {
        if (_refused.value === refused) _refused.value = null
    }

    /**
     * Whether an episode is ticked, for a retry: the server may have taken
     * the change it refused, and the user may have made it again by hand. A
     * second mark would then be a second viewing.
     */
    private fun ticked(episodeId: Long): Boolean {
        val shown = _seasons.value ?: return _progress.value?.nextEpisodeId != episodeId
        return shown.seasons.any { season -> season.episodes.any { it.id == episodeId && it.watched } }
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
        if (!title.isSeries) return

        // One that fails leaves it as it was: still no switch, or the last
        // position known.
        repository.notificationSettings().valueOrNull()?.let { settings ->
            _notifyNewEpisodes.value = bell(settings)
        }
    }

    /**
     * Where the bell stands, or null for none: while the server cannot send to
     * Android, or with new episodes turned off in Settings, a bell would be a
     * switch that does nothing (#422).
     */
    private fun bell(settings: NotificationSettingsResponse): Boolean? {
        if (!settings.reachesAndroid || !settings.enabled) return null
        // Absent means un-muted, which is the default: the server keeps a
        // row only for a series the user has turned off.
        return settings.series.firstOrNull { it.titleId == titleId }?.newEpisodes ?: true
    }

    /** Mutes or un-mutes new-episode notifications for this series. */
    fun setNotifyNewEpisodes(on: Boolean) {
        val previous = _notifyNewEpisodes.value
        _notifyNewEpisodes.value = on
        viewModelScope.launch {
            when (val result = repository.setSeriesNotification(titleId, on)) {
                is ApiResult.Success -> _notifyNewEpisodes.value = bell(result.value)
                // Put it back rather than leaving a switch that says something
                // the server does not, and say so: a switch that moves back by
                // itself looks broken.
                is ApiResult.Failure -> {
                    _notifyNewEpisodes.value = previous
                    refuse(Refused { setNotifyNewEpisodes(on) })
                }
            }
        }
    }

    fun selectSeason(seasonNumber: Int) {
        _selectedSeason.value = seasonNumber
    }

    /** Marks or unmarks one episode. */
    fun toggleEpisode(episodeId: Long, currentlyWatched: Boolean, offerCatchUp: Boolean = true) {
        _catchUpOffer.value = null
        val all = _seasons.value?.seasons.orEmpty()
        val episode = all.flatMap { it.episodes }.firstOrNull { it.id == episodeId }
        // Counted before the write, from the list on screen.
        val earlier = episode?.takeIf { !currentlyWatched }?.let { earlierUnwatched(it, all) } ?: 0
        val first = !currentlyWatched && startsTracking
        viewModelScope.launch {
            val written = make(
                TitleChange.Episode(episodeId, watched = !currentlyWatched),
                owes = Read.WATCHED,
                episode = episode?.code,
                retry = {
                    if (ticked(episodeId) == currentlyWatched) toggleEpisode(episodeId, currentlyWatched, offerCatchUp)
                },
            ) {
                if (currentlyWatched) {
                    offline.unmarkEpisode(episodeId)
                } else {
                    offline.markEpisodeWatched(episodeId, titleId, UsageEvent.EpisodeSource.DETAILS)
                }
            }
            if (first && written == OfflineRepository.Written.Sent) sayAdded()
            // Not from the episode sheet, which is about the one episode.
            if (written !is OfflineRepository.Written.Failed && offerCatchUp && episode != null && earlier > 0) {
                _marked.value = null
                _catchUpOffer.value = CatchUpOffer(episodeId = episode.id, code = episode.code, earlier = earlier)
            }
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
        // Whatever gap the offer was about, this fills it or moves it.
        _catchUpOffer.value = null
        // What this will tick, read before the write, so an undo unticks
        // exactly these and leaves what was watched before alone.
        val ticking = _seasons.value?.seasons.orEmpty().let { all ->
            all.flatMap { it.episodes }.firstOrNull { it.id == episodeId }?.let { unwatchedUpTo(it, all) }.orEmpty()
        }
        val before = statusNow
        // This one included.
        val asked = statusesAsked + 1
        val first = startsTracking
        viewModelScope.launch {
            val written = make(TitleChange.UpTo(episodeId), owes = Read.WATCHED, retry = { markUpTo(episodeId) }) {
                offline.markWatchedUpTo(episodeId, titleId)
            }
            if (written !is OfflineRepository.Written.Failed) {
                offerUndo(ticking, before, asked, added = first && written == OfflineRepository.Written.Sent)
            }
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
        val all = _seasons.value?.seasons.orEmpty()
        val season = all.firstOrNull { it.seasonNumber == seasonNumber } ?: return
        if (season.episodes.none { it.aired && !it.watched }) return
        _catchUpOffer.value = null
        val first = season.episodes.filter { it.aired }.minByOrNull { it.episodeNumber }
        val earlier = first?.let { earlierUnwatched(it, all) } ?: 0
        val ticking = season.episodes.filter { it.aired && !it.watched }.sortedBy { it.episodeNumber }.map { it.id }
        val before = statusNow
        // This one included.
        val asked = statusesAsked + 1
        val starts = startsTracking
        viewModelScope.launch {
            val written = make(
                TitleChange.Season(seasonNumber),
                owes = Read.WATCHED,
                retry = { markSeason(seasonNumber) },
            ) { offline.markSeasonWatched(titleId, seasonNumber) }
            if (written is OfflineRepository.Written.Failed) return@launch
            val added = starts && written == OfflineRepository.Written.Sent
            if (first != null && earlier > 0) {
                if (added) sayAdded()
                _marked.value = null
                _catchUpOffer.value = CatchUpOffer(episodeId = first.id, code = first.code, earlier = earlier)
            } else {
                offerUndo(ticking, before, asked, added)
            }
        }
    }

    /**
     * Takes a finished season back, all of it (#415): the way back from a
     * series or a season marked by mistake once the Undo has gone.
     *
     * The viewings go from the history with it, as when one episode is
     * unticked, which is why the screen asks first.
     */
    fun unmarkSeason(seasonNumber: Int) {
        val season = _seasons.value?.seasons.orEmpty().firstOrNull { it.seasonNumber == seasonNumber } ?: return
        _catchUpOffer.value = null
        _marked.value = null
        takeBack(
            season.episodes.filter { it.watched }.sortedBy { it.episodeNumber }.map { it.id },
            status = null,
            usage = UsageEvent.EPISODE_UNWATCHED,
        )
    }

    /**
     * @param before what the library entry said, which the marks may have moved
     * @param asked [statusesAsked] by then
     * @param added whether the marks put the series in the library
     */
    private fun offerUndo(ids: List<Long>, before: LibraryEntry.Status?, asked: Int, added: Boolean = false) {
        if (ids.isEmpty()) return
        _marked.value = Marked(ids, _title.value.contentOrNull()?.primaryTitle.orEmpty(), before, asked, added)
    }

    /**
     * Whether the next mark is what puts the series in the library: the server
     * adds one that is not there with its first episode (#407), and the screen
     * says so (#491). Not again for a second tick made before the entry of the
     * first has been read.
     */
    private val startsTracking: Boolean
        get() {
            val title = _title.value.contentOrNull() ?: return false
            return title.library == null && _adding.value == Adding.NO && (kept + underway).none { it.ticks }
        }

    private fun sayAdded() {
        _added.value = Added(_title.value.contentOrNull()?.primaryTitle ?: return)
    }

    /** The user has been told. */
    fun addedShown(added: Added) {
        if (_added.value === added) _added.value = null
    }

    /**
     * What the library entry says, before a change that may move it. A tick
     * takes the series on, which the entry shows only once it has been read
     * again: a second one made before that must not remember On hold.
     */
    private val statusNow: LibraryEntry.Status?
        get() {
            val shown = _title.value.contentOrNull()?.library?.status
            if (shown == null || shown == LibraryEntry.Status.COMPLETED) return shown
            val last = (kept + underway).lastOrNull { it.ticks || it is TitleChange.Status }
            return if (last?.ticks == true) LibraryEntry.Status.WATCHING else shown
        }

    /**
     * How often something that moves this title's status has been asked for,
     * on any screen: a status chosen, or episodes marked.
     */
    private val statusesAsked: Int
        get() = offline.marksMade(titleId) +
            (_title.value.contentOrNull()?.library?.let { offline.statusesAsked(it.itemId) } ?: 0)

    /** Takes back what [marked] did, and nothing that was there before. */
    fun undo(marked: Marked) {
        undoShown(marked)
        // Not Watched, for a series that had new episodes: the server takes
        // that for all of them and would tick them again.
        val status = marked.status?.takeIf { it != LibraryEntry.Status.COMPLETED }
        takeBack(marked.ids, status, marked.asked)
    }

    /** The Undo has had its time, or was used. */
    fun undoShown(marked: Marked) {
        if (_marked.value === marked) _marked.value = null
    }

    /**
     * Unticks several episodes, and puts a status back: all on screen at
     * once, and one change on its way to the server, so that what is tapped
     * next comes after all of it.
     *
     * @param ids in the order they aired. Taken back from the last one, so
     *   that what comes next is guessed right.
     * @param status not put back over one asked for since, [asked] says
     * @param usage for an unwatching, which an undo of a mark is not
     */
    private fun takeBack(
        ids: List<Long>,
        status: LibraryEntry.Status?,
        asked: Int = 0,
        usage: UsageEvent? = null,
    ) {
        val entry = _title.value.contentOrNull()?.library?.itemId
        val back = status?.takeIf {
            // One this build does not know cannot be sent (#438).
            entry != null && asked == statusesAsked && it != LibraryEntry.Status.unknown_default_open_api
        }
        val changes = ids.asReversed().map { TitleChange.Episode(it, watched = false) } +
            listOfNotNull(back?.let(TitleChange::Status))
        if (changes.isEmpty()) return
        underway += changes
        show()
        viewModelScope.launch {
            val (done, written) = offline.takeBack(
                ids.asReversed(),
                undo = usage == null,
                status = back?.let { entry!! to UpdateWatchlistItem.Status.valueOf(it.name) },
                usage = usage,
            )
            changes.forEach { underway.remove(it) }
            if (done > 0) {
                kept = kept + changes.take(done)
                untold = true
            }
            if (written is OfflineRepository.Written.Failed) {
                val left = ids.dropLast(done)
                refuse(Refused { takeBack(left, status, asked, usage) })
            }
            waits = said?.changesIn(offline.waiting()).orEmpty().isNotEmpty()
            show()
            if (untold && underway.isEmpty()) libraryChanged()
            if (waits) makeUpForReads() else read(Read.EVERYTHING)
        }
    }

    /**
     * How many episodes "Watched" for the whole series would tick (#415):
     * the aired ones of the main run that are left. None for a film, and null
     * while neither the episodes nor the count of a series has been read.
     */
    fun episodesLeft(): Int? {
        if (_title.value.contentOrNull()?.titleType != TitleResponse.TitleType.TV_SERIES) return 0
        val seasons = _seasons.value ?: return _progress.value?.let { it.airedEpisodes - it.watchedEpisodes }
        return unwatchedMainRun(seasons.seasons).size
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
     * Says so at once, and reads the entry afterwards rather than guessing it:
     * the server assigns the item id everything else on this screen needs, and
     * inventing one locally would give the rating control something to write
     * to that does not exist.
     */
    fun addToLibrary(title: TitleResponse) {
        // Added already, and the button has not gone yet.
        if (_adding.value != Adding.NO || _title.value.contentOrNull()?.library != null) return
        val request = AddToWatchlist(
            providerId = title.providerId,
            titleType = AddToWatchlist.TitleType.valueOf(title.titleType.value),
        )
        viewModelScope.launch {
            make(TitleChange.Added, owes = Read.EVERYTHING, retry = { addToLibrary(title) }) {
                offline.addToLibrary(request, UsageEvent.AddSource.DETAILS)
            }
        }
    }

    /**
     * For a series, Watched ticks every aired episode with it (#168): the
     * screen asks first, and an Undo follows that puts back both (#415).
     */
    fun setStatus(itemId: Long, status: UpdateWatchlistItem.Status) {
        // One snackbar, one question: this answers what was offered before.
        _catchUpOffer.value = null
        val before = statusNow
        val ticking = when (status) {
            UpdateWatchlistItem.Status.COMPLETED -> unwatchedMainRun(_seasons.value?.seasons.orEmpty()).map { it.id }
            else -> emptyList()
        }
        updateEntry(
            itemId,
            UpdateWatchlistItem(status = status),
            TitleChange.Status(LibraryEntry.Status.valueOf(status.name)),
        ) { asked, _ -> offerUndo(ticking, before, asked) }
    }

    /**
     * Records what the user thought of it, out of ten.
     *
     * Ten because that is the scale the column has held since the first
     * migration, and the one both the TMDB and IMDb figures beside it are on;
     * [RatingBlock] shows it as five stars in halves.
     *
     * @param rating 1 to 10, or null to remove the rating
     */
    fun setRating(itemId: Long, rating: Int?) {
        _filmRatedHigh.value = null
        val thisOne = Any()
        newestRating = thisOne
        updateEntry(itemId, ratingUpdate(rating), TitleChange.Rating(rating)) { _, written ->
            // Not for a rating corrected meanwhile, nor for one that waits for
            // a connection, where nothing could be shown.
            if (newestRating !== thisOne || written !is OfflineRepository.Written.Sent) return@updateEntry
            val film = _title.value.contentOrNull()?.titleType == TitleResponse.TitleType.MOVIE
            if (film && rating != null && rating >= ReviewPrompt.HAPPY_RATING) _filmRatedHigh.value = Any()
        }
    }

    fun removeFromLibrary(itemId: Long) {
        val shown = _title.value.contentOrNull() ?: return
        // Removed already, and the button has not gone yet.
        val library = shown.library ?: return
        viewModelScope.launch {
            make(TitleChange.Removed, owes = Read.EVERYTHING, retry = { removeFromLibrary(itemId) }) {
                offline.removeFromLibrary(
                    itemId,
                    UsageEvent.MediaType.of(shown.titleType.value),
                    wasOnWatchlist = library.status == LibraryEntry.Status.WATCHLIST,
                )
            }
        }
    }

    private fun updateEntry(
        itemId: Long,
        update: UpdateWatchlistItem,
        change: TitleChange,
        then: (asked: Int, written: OfflineRepository.Written) -> Unit = { _, _ -> },
    ) {
        // This one included.
        val asked = statusesAsked + 1
        val type = _title.value.contentOrNull()?.let { UsageEvent.MediaType.of(it.titleType.value) }
        viewModelScope.launch {
            val written = make(change, owes = Read.EVERYTHING, retry = { updateEntry(itemId, update, change, then) }) {
                offline.updateLibraryItem(itemId, update, type, UsageEvent.AddSource.DETAILS)
            }
            if (written !is OfflineRepository.Written.Failed) then(asked, written)
        }
    }

    /**
     * Asked, or left it: one rating is one moment, also when the screen comes
     * back.
     *
     * @param moment not one that has begun since
     */
    fun filmRatedHighSeen(moment: Any) {
        _filmRatedHigh.compareAndSet(moment, null)
    }

    /** Dismisses the confirmation, so it does not outlive the moment. */
    fun clearFilmLog() {
        _filmLog.value = null
    }

    /**
     * Records the next unwatched episode as watched.
     *
     * This is the interaction the product is judged on, so it has to feel
     * certain: the count and the button move on with the tap, and the sheet
     * opens as soon as the mark is in. Progress is read again afterwards,
     * because the server owns what "next" means.
     */
    fun markNextEpisodeWatched() {
        val progress = _progress.value ?: return
        val next = progress.nextEpisodeId ?: return
        // Read before the mark: with it progress moves on to the episode
        // after this one.
        logEpisode(next, progress.nextEpisodeCode, progress.nextEpisodeName)
    }

    private fun logEpisode(next: Long, code: String?, name: String?) {
        if (_marking.value) return
        _catchUpOffer.value = null
        val first = startsTracking

        viewModelScope.launch {
            // Busy until the mark is in: a double tap would log two episodes.
            // The rating on the sheet has its own busy state, so it answers
            // throughout.
            _marking.value = true
            val written = make(
                TitleChange.Episode(next, watched = true),
                owes = Read.WATCHED,
                episode = code,
                // This episode, not whichever is next by then.
                retry = { if (!ticked(next)) logEpisode(next, code, name) },
            ) { offline.markEpisodeWatched(next, titleId, UsageEvent.EpisodeSource.DETAILS) }
            _marking.value = false
            if (written is OfflineRepository.Written.Failed) return@launch

            // The sheet holds its own copy of the title's name. From the
            // sheet's last copy when one is open.
            val previous = _loggedEpisode.value
            _loggedEpisode.value = LoggedEpisode(
                episodeId = next,
                code = code,
                name = name,
                titleName = previous?.titleName ?: _title.value.contentOrNull()?.primaryTitle.orEmpty(),
                watchedAt = LocalTime.now(),
                queued = written == OfflineRepository.Written.Queued,
                next = nextOnSheet(),
                milestone = milestoneAfter(next),
                // Kept until the new figure arrives, so the line does not blink.
                streak = previous?.streak,
            )
            if (first && written == OfflineRepository.Written.Sent) sayAdded()
            // What was said about the episode before this one goes to the
            // server in the background: Next must not wait on it.
            previous?.let { saveReview(it) }
            if (written != OfflineRepository.Written.Sent) return@launch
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
     * the server. A sheet that has closed is sent from its last snapshot,
     * and kept when there is no connection (#439). Writes go one at a time, in
     * order; repeating one is harmless.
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
            if (closed != null) {
                val written = offline.reviewEpisode(closed.episodeId, review.asSent())
                closedReviews.removeFirst()
                // Not found: the viewing was taken back, and this with it.
                if (written is OfflineRepository.Written.Failed && written.failure != ApiResult.Failure.NotFound) {
                    refuse(Refused(closed.code) { saveReview(closed) })
                }
                continue
            }
            val saved = repository.reviewEpisodeWatch(target.episodeId, review.asSent()) is ApiResult.Success
            val open = _loggedEpisode.value
            if (open == null || !open.sameViewing(target)) continue
            if (saved) {
                _loggedEpisode.update { it?.copy(savedReview = review, reviewFailed = false) }
            } else {
                _loggedEpisode.update { it?.copy(reviewFailed = true) }
                // The sheet offers to try again; one that closed meanwhile
                // has nobody to.
                if (closedReviews.isEmpty()) return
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

    /**
     * Tells the Library and Up Next behind this screen that what they show
     * has changed. They keep their rows while this screen is open and the
     * Library has no reload of its own on return, so without this a series
     * just added, finished or removed here kept its old row there until a
     * pull to refresh.
     */
    private fun libraryChanged() {
        untold = false
        profileEvents.watchesChanged()
    }

    /** Left in the middle of a run of ticks: said now rather than not at all. */
    override fun onCleared() {
        if (untold || underway.isNotEmpty()) libraryChanged()
        // Reviews still to be sent do not go with the screen (#439). One that
        // is on its way may go twice, which is harmless.
        (closedReviews + listOfNotNull(_loggedEpisode.value))
            .filterNot { it.queued || it.review.sameContentAs(it.savedReview) }
            .forEach { offline.reviewEpisodeLater(it.episodeId, it.review.asSent()) }
    }

    /** An episode just ticked, and how many before it are still unwatched. */
    data class CatchUpOffer(val episodeId: Long, val code: String, val earlier: Int)

    /**
     * Episodes ticked together. Not a data class: two alike are still two.
     *
     * @param ids in the order they aired
     * @param status what the library entry said before, if there was one
     * @param asked how often a status had been asked for by then
     * @param added whether this put the series in the library
     */
    class Marked(
        val ids: List<Long>,
        val title: String,
        val status: LibraryEntry.Status?,
        val asked: Int,
        val added: Boolean = false,
    )

    /** A series that is in the library since its first mark. Not a data class, as [Marked]. */
    class Added(val title: String)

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

        /** The aired episodes of the series proper that are not watched, in order. */
        fun unwatchedMainRun(seasons: List<SeasonResponse>): List<EpisodeResponse> = seasons
            .filter { it.seasonNumber > 0 }
            .flatMap { it.episodes }
            .filter { it.aired && !it.watched }
            .sortedWith(compareBy({ it.seasonNumber }, { it.episodeNumber }))

        /**
         * What "mark all up to here" ticks. From a special that is nothing:
         * the server leaves specials out, both ways.
         */
        fun unwatchedUpTo(target: EpisodeResponse, seasons: List<SeasonResponse>): List<Long> =
            unwatchedMainRun(seasons).filter {
                it.seasonNumber < target.seasonNumber ||
                    (it.seasonNumber == target.seasonNumber && it.episodeNumber <= target.episodeNumber)
            }.map { it.id }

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
        /** The episode after this one, or null when there is none. */
        val next: Next? = null,
        /** The season or series this episode completed (#482). */
        val milestone: Milestone? = null,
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

            fun asSent() = ReviewWatch(rating = rating, mood = mood, note = trimmedNote)

            /** Whether the server would store the same thing for both. */
            fun sameContentAs(other: Review): Boolean =
                rating == other.rating && mood == other.mood && trimmedNote == other.trimmedNote
        }

        data class Next(val code: String, val name: String?)
        data class Streak(val current: Int, val longest: Int)
    }
}

private val TitleResponse.isSeries: Boolean get() = titleType == TitleResponse.TitleType.TV_SERIES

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
