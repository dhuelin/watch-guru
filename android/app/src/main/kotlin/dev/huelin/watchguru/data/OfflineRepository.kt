package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.LogMovieWatched
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.PendingMutation
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.data.offline.SyncEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The repository, with the train journey accounted for (#14).
 *
 * Wraps [WatchGuruRepository] rather than living inside it, so the network
 * layer stays a thin, testable mapping of one call to one result and the
 * decisions about what to cache and what to queue are visible in one place.
 *
 * Two behaviours, and they are not symmetric:
 *
 * - **Reads** go to the network first and fall back to the last snapshot.
 *   Never the other way round: showing a stale library to someone with a
 *   working connection would be a bug.
 * - **Writes** go to the network first and fall back to the queue, and the
 *   caller is told it succeeded. That is the point -- marking an episode on a
 *   train has to feel like it worked, because it did.
 *
 * And one rule over both (#412): **changes reach the server in the order they
 * were made.** One change is sent at a time, and never past one that still
 * waits: what waits is sent first, and if it cannot be, the new change waits
 * behind it. A status set once the signal is back would otherwise be undone
 * by the older one from the tunnel, replayed after it.
 */
class OfflineRepository(
    private val network: WatchGuruRepository,
    private val cache: SnapshotCache,
    private val queue: MutationQueue,
    private val clock: () -> Instant = Instant::now,
    /**
     * Where the library snapshot is written and read. The whole library is
     * megabytes of JSON for a large one, and the Library asks from the main
     * thread.
     */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Told what the user did, once a write has been sent or queued, for
     * analytics. Not on a replay from the queue: that is the same action,
     * reported once already.
     */
    private val onUsage: (UsageEvent) -> Unit = {},
    /**
     * Told how each run through the queue ended, whoever started it: the
     * return to the foreground, the network coming back, or a change that
     * found others waiting. What was sent changes what the screens should
     * show, and what was lost is something the user is owed a word about.
     */
    private val onSynced: (SyncEngine.Outcome) -> Unit = {},
    /**
     * Called after any write, sent or queued.
     *
     * The home-screen widget draws the same Up Next this repository serves, and
     * a widget still showing an episode the user marked half an hour ago is the
     * complaint that gets a widget removed. A callback rather than a dependency
     * on Glance: this class stays free of Android, which is what keeps it under
     * test on a plain JVM.
     */
    private val onWrite: () -> Unit = {},
) {

    private val engine = SyncEngine(queue, clock) { mutation -> patient { replay(mutation) } }

    /**
     * Whose turn it is to talk to the server about a change: one write or
     * one run through the queue at a time, in the order they asked.
     */
    private val turn = Mutex()

    private val _pending = MutableStateFlow(queue.pending().size)

    /**
     * How many changes wait, for the UI to show honestly. Moves the moment a
     * change is queued or sent, not on the next return to the foreground.
     */
    val pending: StateFlow<Int> = _pending.asStateFlow()

    private val _lost = MutableStateFlow(0)

    /**
     * Changes the server would not take and the user has not been told about
     * yet: refused outright, or given up after a day of server failures.
     * Rare, and never silent: something they did is not going to happen.
     */
    val lost: StateFlow<Int> = _lost.asStateFlow()

    /** The user has been told. */
    fun lostShown() {
        _lost.value = 0
    }

    /**
     * The whole library, from the network when possible.
     *
     * Every page, not only the first (#400): the Library filters and selects
     * from what it holds, so a title on a later page would look lost.
     *
     * A cached answer is returned only for [ApiResult.Failure.Offline]. An
     * upstream error means the backend is up and answering, so its answer --
     * including an empty one -- is the truth; substituting a snapshot there
     * would hide a real state from the user.
     */
    suspend fun library(
        status: WatchlistControllerApi.StatusListWatchlist? = null,
    ): ApiResult<List<WatchlistItemResponse>> {
        val started = generation
        val result = everyPage(LIBRARY_PAGE_SIZE, LIBRARY_MAX_PAGES, WatchlistItemResponse::id) { page ->
            network.library(status, page, LIBRARY_PAGE_SIZE)
        }
        if (result is ApiResult.Success) {
            // Only the unfiltered list is worth caching: it is what the app
            // opens on, and caching every filter would store several
            // overlapping copies of the same rows.
            if (status == null) {
                withContext(io) {
                    keep(started, SnapshotCache.LIBRARY, ListSerializer(WatchlistItemResponse.serializer()), result.value)
                }
            }
            return result
        }
        if (result is ApiResult.Failure.Offline && status == null) {
            withContext(io) { cached(SnapshotCache.LIBRARY, ListSerializer(WatchlistItemResponse.serializer())) }
                ?.let { return ApiResult.Success(it) }
        }
        return result
    }

    suspend fun upNext(limit: Int = 20): ApiResult<List<UpNextResponse>> {
        val started = generation
        val result = network.upNext(limit)
        if (result is ApiResult.Success) {
            keep(started, SnapshotCache.UP_NEXT, ListSerializer(UpNextResponse.serializer()), result.value)
            return ApiResult.Success(withoutWaiting(result.value))
        }
        if (result is ApiResult.Failure.Offline) {
            cached(SnapshotCache.UP_NEXT, ListSerializer(UpNextResponse.serializer()))
                ?.let { return ApiResult.Success(withoutWaiting(it)) }
        }
        return result
    }

    /**
     * Up Next without the episodes whose mark waits in the queue (#412).
     *
     * The server does not know about those marks yet, and the last snapshot
     * is older still, so both go on offering an episode the user has already
     * marked. Tapping it again was how a tunnel turned into rewatches. Which
     * episode comes after it only the server can say, so the card goes and
     * comes back with the next episode once the mark has been sent.
     */
    private fun withoutWaiting(entries: List<UpNextResponse>): List<UpNextResponse> {
        val waiting = queue.pending().mapNotNullTo(HashSet()) { mutation ->
            when (mutation) {
                is PendingMutation.MarkEpisodeWatched -> mutation.episodeId
                is PendingMutation.MarkWatchedUpTo -> mutation.episodeId
                else -> null
            }
        }
        return if (waiting.isEmpty()) entries else entries.filterNot { it.nextEpisodeId in waiting }
    }

    /**
     * The release calendar between two days, for the Coming up widget (#281).
     *
     * Network first and the last answer when offline, like [upNext], so a
     * phone without signal still shows the week ahead; the widget drops the
     * days that have passed.
     */
    suspend fun comingUp(from: LocalDate, to: LocalDate): ApiResult<List<ComingUpResponse>> {
        val started = generation
        val result = network.comingUp(from, to)
        if (result is ApiResult.Success) {
            keep(started, SnapshotCache.COMING_UP, ListSerializer(ComingUpResponse.serializer()), result.value)
            return result
        }
        if (result is ApiResult.Failure.Offline) {
            cached(SnapshotCache.COMING_UP, ListSerializer(ComingUpResponse.serializer()))
                ?.let { return ApiResult.Success(it) }
        }
        return result
    }

    /**
     * Marks an episode watched, queueing it if there is no network.
     *
     * Returns [Queued] rather than a [WatchEventResponse][
     * dev.huelin.watchguru.api.models.WatchEventResponse] in that case: the
     * screen has to know the difference, because it cannot show a server id it
     * does not have, and pretending otherwise is how an optimistic UI ends up
     * lying.
     *
     * @param onSent given the server's id for the new history entry when the
     *   mark was sent rather than queued. It is what makes an exact undo
     *   possible: deleting that one entry takes back this viewing and nothing
     *   else, where unmarking the episode would also erase earlier viewings of
     *   it.
     */
    suspend fun markEpisodeWatched(
        episodeId: Long,
        titleId: Long,
        source: UsageEvent.EpisodeSource,
        onSent: (eventId: Long) -> Unit = {},
    ): Written {
        // A mark of this episode that still waits is this same viewing (a
        // card that still offered it, a second tap on the widget): its time
        // and its reference are used again, so the server files one viewing
        // whichever of the two arrives, or both (#412).
        val waiting = queue.waitingMark(episodeId)
        val watchedAt = waiting?.let { Instant.ofEpochSecond(it.watchedAtEpochSecond) } ?: clock()
        // Minted here, before the first attempt, and reused by every replay of
        // it: a reference made at send time would be a new one each try, which
        // is the same as having none.
        val clientRef = waiting?.clientRef ?: newClientRef()
        return write(
            UsageEvent.episodeWatched(source),
            build = { id ->
                PendingMutation.MarkEpisodeWatched(
                    id = id,
                    episodeId = episodeId,
                    titleId = titleId,
                    watchedAtEpochSecond = watchedAt.epochSecond,
                    clientRef = clientRef,
                )
            },
        ) {
            network.markEpisodeWatched(
                LogEpisodeWatched(
                    clientRef = clientRef,
                    episodeId = episodeId,
                    watchedAt = watchedAt.atOffset(ZoneOffset.UTC),
                )
            ).also { result -> if (result is ApiResult.Success) onSent(result.value.id) }
        }
    }

    /**
     * Logs a film, on the date the user says they watched it.
     *
     * Queued like everything else, which is the reason the reference matters
     * more here than anywhere: a film log is not idempotent server-side -- a
     * second one is a rewatch -- so without it a reply lost on a train would
     * become a film the user watched twice.
     */
    suspend fun logFilmWatched(titleId: Long, watchedAt: Instant): Written {
        val clientRef = newClientRef()
        return write(
            UsageEvent.FILM_WATCHED,
            build = { id ->
                PendingMutation.LogFilmWatched(
                    id = id,
                    titleId = titleId,
                    watchedAtEpochSecond = watchedAt.epochSecond,
                    clientRef = clientRef,
                )
            },
        ) {
            network.logFilmWatched(
                LogMovieWatched(
                    clientRef = clientRef,
                    titleId = titleId,
                    watchedAt = watchedAt.atOffset(ZoneOffset.UTC),
                )
            )
        }
    }

    /** @param counted false for an undo, which takes back a mark rather than unwatching. */
    suspend fun unmarkEpisode(episodeId: Long, counted: Boolean = false): Written =
        write(
            if (counted) UsageEvent.EPISODE_UNWATCHED else null,
            build = { id -> PendingMutation.UnmarkEpisode(id, episodeId) },
        ) { network.unmarkEpisode(episodeId) }

    suspend fun markWatchedUpTo(episodeId: Long): Written =
        write(
            UsageEvent.EPISODES_CAUGHT_UP,
            build = { id -> PendingMutation.MarkWatchedUpTo(id, episodeId) },
        ) { network.markWatchedUpTo(episodeId) }

    suspend fun markSeasonWatched(titleId: Long, seasonNumber: Int): Written =
        write(
            UsageEvent.SEASON_WATCHED,
            build = { id -> PendingMutation.MarkSeasonWatched(id, titleId, seasonNumber) },
        ) { network.markSeasonWatched(titleId, seasonNumber) }

    /** @param source where the add was made, for analytics. */
    suspend fun addToLibrary(request: AddToWatchlist, source: UsageEvent.AddSource): Written {
        val type = UsageEvent.MediaType.of(request.titleType.value)
        // A plain add lands on the Watchlist; so does a quick "Watchlist".
        val onWatchlist = request.status == null || request.status == AddToWatchlist.Status.WATCHLIST
        return write(
            listOfNotNull(
                UsageEvent.titleAdded(type),
                if (onWatchlist) UsageEvent.watchlistAdded(type, source) else null,
            ),
            build = { id ->
                PendingMutation.AddToLibrary(
                    id, request.providerId, request.titleType.name, request.status?.name,
                )
            },
        ) { network.addToLibrary(request) }
    }

    /**
     * @param mediaType what the title is, so a move to the Watchlist is
     *   counted (with [source]); null counts only a rating.
     */
    suspend fun updateLibraryItem(
        itemId: Long,
        update: UpdateWatchlistItem,
        mediaType: UsageEvent.MediaType? = null,
        source: UsageEvent.AddSource? = null,
    ): Written =
        write(
            listOfNotNull(
                update.rating?.let { UsageEvent.titleRated(it.toDouble()) },
                if (update.status == UpdateWatchlistItem.Status.WATCHLIST && mediaType != null && source != null) {
                    UsageEvent.watchlistAdded(mediaType, source)
                } else {
                    null
                },
            ),
            build = { id ->
                PendingMutation.UpdateLibraryItem(
                    id = id,
                    itemId = itemId,
                    status = update.status?.name,
                    rating = update.rating?.toDouble(),
                    clearRating = update.clearRating,
                )
            },
        ) { network.updateLibraryItem(itemId, update) }

    /** @param wasOnWatchlist counted as a Watchlist removal rather than a title removal. */
    suspend fun removeFromLibrary(itemId: Long, mediaType: UsageEvent.MediaType, wasOnWatchlist: Boolean): Written =
        write(
            if (wasOnWatchlist) UsageEvent.watchlistRemoved(mediaType) else UsageEvent.titleRemoved(mediaType),
            build = { id -> PendingMutation.RemoveFromLibrary(id, itemId) },
        ) { network.removeFromLibrary(itemId) }

    /**
     * Sends whatever is queued.
     *
     * Called when the app comes to the foreground, when the network comes
     * back, and before any new change is sent, not on a timer -- a timer
     * would either be too slow to feel immediate or too fast to be polite.
     */
    suspend fun sync(): SyncEngine.Outcome = turn.withLock { drain() }

    /** One run through the queue. Only ever called by whoever holds [turn]. */
    private suspend fun drain(): SyncEngine.Outcome {
        val outcome = engine.sync()
        _pending.value = queue.pending().size
        if (outcome.lost > 0) _lost.update { it + outcome.lost }
        onSynced(outcome)
        return outcome
    }

    /**
     * Bumped on sign-out. A read that was in flight then must not keep its
     * answer: written after the snapshots were cleared, it would be the
     * previous user's library on the next person's offline screen.
     */
    @Volatile
    private var generation = 0
    private val snapshots = Any()

    /** Keeps a snapshot, unless the user signed out since the read began. */
    private fun <T> keep(started: Int, key: String, serializer: KSerializer<T>, value: T) {
        synchronized(snapshots) {
            if (generation == started) cache.put(key, serializer, value)
        }
    }

    /** Signing out must leave nothing of the previous user behind. */
    fun clearLocalData() {
        synchronized(snapshots) {
            generation += 1
            cache.evict(SnapshotCache.LIBRARY)
            cache.evict(SnapshotCache.UP_NEXT)
            cache.evict(SnapshotCache.COMING_UP)
        }
        queue.clear()
        _pending.value = 0
        _lost.value = 0
    }

    /** Long enough that two phones cannot collide, short enough for the field. */
    private fun newClientRef(): String = java.util.UUID.randomUUID().toString()

    private fun <T> cached(key: String, serializer: KSerializer<T>): T? =
        // No maxAge: a library the user last saw a week ago still beats an
        // empty screen on a train, and the UI says how old it is.
        cache.get(key, serializer)?.value

    private suspend fun write(
        usage: UsageEvent?,
        build: (Long) -> PendingMutation,
        send: suspend () -> ApiResult<*>,
    ): Written = write(listOfNotNull(usage), build, send)

    /**
     * One change, in its turn.
     *
     * Not cancelled with its caller: a change is made on a screen, and the
     * screen may be gone a moment later (marked, then straight back to the
     * list). Waiting for the turn made that moment longer, and a change
     * dropped half-way would be neither sent nor kept. It always ends, since
     * every call in it has a time limit.
     *
     * @param build the change as the queue keeps it, should it have to wait
     * @param send the call that makes it. Not made at all while older changes
     *   wait and cannot be sent: this one then waits behind them.
     */
    private suspend fun write(
        usage: List<UsageEvent>,
        build: (Long) -> PendingMutation,
        send: suspend () -> ApiResult<*>,
    ): Written = withContext(NonCancellable) {
        turn.withLock {
            if (queue.pending().isNotEmpty()) {
                drain()
                if (queue.pending().isNotEmpty()) return@withLock queued(usage, build)
            }
            when (val result = patient(send)) {
                is ApiResult.Success -> {
                    onWrite()
                    usage.forEach(onUsage)
                    Written.Sent
                }
                is ApiResult.Failure.Offline -> queued(usage, build)
                // Anything the server actually answered is a real failure.
                // Queueing a rejected change would replay it later and reject
                // it again, and nothing local changed, so nothing needs
                // redrawing.
                is ApiResult.Failure -> Written.Failed(result)
            }
        }
    }

    private fun queued(usage: List<UsageEvent>, build: (Long) -> PendingMutation): Written {
        queue.enqueue(build)
        _pending.value = queue.pending().size
        onWrite()
        usage.forEach(onUsage)
        return Written.Queued
    }

    /**
     * A change that has had no answer after [WRITE_PATIENCE_MS] is treated
     * like one that could not be sent: it is queued, and the user is not left
     * watching a spinner for as long as the connection cares to stall. Safe
     * because every change can be sent twice to the same end, which is what
     * the queue relies on anyway.
     */
    private suspend fun patient(call: suspend () -> ApiResult<*>): ApiResult<*> =
        withTimeoutOrNull(WRITE_PATIENCE_MS) { call() } ?: ApiResult.Failure.Offline

    private suspend fun replay(mutation: PendingMutation): ApiResult<*> = when (mutation) {
        // The stored timestamp, not "now": replaying with the current time
        // would file episodes watched last night as watched the moment the
        // train reached signal.
        is PendingMutation.MarkEpisodeWatched -> network.markEpisodeWatched(
            LogEpisodeWatched(
                clientRef = mutation.clientRef,
                episodeId = mutation.episodeId,
                watchedAt = Instant.ofEpochSecond(mutation.watchedAtEpochSecond).atOffset(ZoneOffset.UTC),
            )
        )
        is PendingMutation.LogFilmWatched -> network.logFilmWatched(
            LogMovieWatched(
                clientRef = mutation.clientRef,
                titleId = mutation.titleId,
                watchedAt = Instant.ofEpochSecond(mutation.watchedAtEpochSecond).atOffset(ZoneOffset.UTC),
            )
        )
        is PendingMutation.UnmarkEpisode -> network.unmarkEpisode(mutation.episodeId)
        is PendingMutation.MarkWatchedUpTo -> network.markWatchedUpTo(mutation.episodeId)
        is PendingMutation.MarkSeasonWatched -> network.markSeasonWatched(mutation.titleId, mutation.seasonNumber)
        is PendingMutation.AddToLibrary -> network.addToLibrary(
            AddToWatchlist(
                providerId = mutation.providerId,
                titleType = AddToWatchlist.TitleType.valueOf(mutation.titleType),
                status = mutation.status?.let { runCatching { AddToWatchlist.Status.valueOf(it) }.getOrNull() },
            )
        )
        is PendingMutation.UpdateLibraryItem -> network.updateLibraryItem(
            mutation.itemId,
            UpdateWatchlistItem(
                rating = mutation.rating?.toBigDecimal(),
                clearRating = mutation.clearRating,
                status = mutation.status
                    ?.let { runCatching { UpdateWatchlistItem.Status.valueOf(it) }.getOrNull() },
            ),
        )
        is PendingMutation.RemoveFromLibrary -> network.removeFromLibrary(mutation.itemId)
    }

    /** What happened to a change the user made. */
    sealed interface Written {
        /** The server has it. */
        data object Sent : Written

        /** Stored locally; it will be sent when there is a network. */
        data object Queued : Written

        /** The server refused it, and the user needs to know. */
        data class Failed(val failure: ApiResult.Failure) : Written
    }
}

/** How long a change waits for the server's answer before it is queued instead. */
const val WRITE_PATIENCE_MS = 15_000L

/** The server's largest page of the library. */
private const val LIBRARY_PAGE_SIZE = 100

/** How many pages of it are read: 5,000 titles, well past any import seen so far. */
private const val LIBRARY_MAX_PAGES = 50
