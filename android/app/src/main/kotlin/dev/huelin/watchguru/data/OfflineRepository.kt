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
import kotlinx.coroutines.withContext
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

    private val sync = SyncEngine(queue) { mutation -> replay(mutation) }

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
            return result
        }
        if (result is ApiResult.Failure.Offline) {
            cached(SnapshotCache.UP_NEXT, ListSerializer(UpNextResponse.serializer()))
                ?.let { return ApiResult.Success(it) }
        }
        return result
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
        val watchedAt = clock()
        // Minted here, before the first attempt, and reused by every replay of
        // it: a reference made at send time would be a new one each try, which
        // is the same as having none.
        val clientRef = newClientRef()
        val result = network.markEpisodeWatched(
            LogEpisodeWatched(
                clientRef = clientRef,
                episodeId = episodeId,
                watchedAt = watchedAt.atOffset(ZoneOffset.UTC),
            )
        )
        if (result is ApiResult.Success) onSent(result.value.id)
        return write(result, UsageEvent.episodeWatched(source)) { id ->
            PendingMutation.MarkEpisodeWatched(
                id = id,
                episodeId = episodeId,
                titleId = titleId,
                watchedAtEpochSecond = watchedAt.epochSecond,
                clientRef = clientRef,
            )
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
            network.logFilmWatched(
                LogMovieWatched(
                    clientRef = clientRef,
                    titleId = titleId,
                    watchedAt = watchedAt.atOffset(ZoneOffset.UTC),
                )
            ),
            UsageEvent.FILM_WATCHED,
        ) { id ->
            PendingMutation.LogFilmWatched(
                id = id,
                titleId = titleId,
                watchedAtEpochSecond = watchedAt.epochSecond,
                clientRef = clientRef,
            )
        }
    }

    /** @param counted false for an undo, which takes back a mark rather than unwatching. */
    suspend fun unmarkEpisode(episodeId: Long, counted: Boolean = false): Written =
        write(network.unmarkEpisode(episodeId), if (counted) UsageEvent.EPISODE_UNWATCHED else null) { id ->
            PendingMutation.UnmarkEpisode(id, episodeId)
        }

    suspend fun markWatchedUpTo(episodeId: Long): Written =
        write(network.markWatchedUpTo(episodeId), UsageEvent.EPISODES_CAUGHT_UP) { id ->
            PendingMutation.MarkWatchedUpTo(id, episodeId)
        }

    suspend fun markSeasonWatched(titleId: Long, seasonNumber: Int): Written =
        write(network.markSeasonWatched(titleId, seasonNumber), UsageEvent.SEASON_WATCHED) { id ->
            PendingMutation.MarkSeasonWatched(id, titleId, seasonNumber)
        }

    /** @param source where the add was made, for analytics. */
    suspend fun addToLibrary(request: AddToWatchlist, source: UsageEvent.AddSource): Written {
        val type = UsageEvent.MediaType.of(request.titleType.value)
        // A plain add lands on the Watchlist; so does a quick "Watchlist".
        val onWatchlist = request.status == null || request.status == AddToWatchlist.Status.WATCHLIST
        return write(
            network.addToLibrary(request),
            listOfNotNull(
                UsageEvent.titleAdded(type),
                if (onWatchlist) UsageEvent.watchlistAdded(type, source) else null,
            ),
        ) { id ->
            PendingMutation.AddToLibrary(
                id, request.providerId, request.titleType.name, request.status?.name,
            )
        }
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
            network.updateLibraryItem(itemId, update),
            listOfNotNull(
                update.rating?.let { UsageEvent.titleRated(it.toDouble()) },
                if (update.status == UpdateWatchlistItem.Status.WATCHLIST && mediaType != null && source != null) {
                    UsageEvent.watchlistAdded(mediaType, source)
                } else {
                    null
                },
            ),
        ) { id ->
            PendingMutation.UpdateLibraryItem(
                id = id,
                itemId = itemId,
                status = update.status?.name,
                rating = update.rating?.toDouble(),
                clearRating = update.clearRating,
            )
        }

    /** @param wasOnWatchlist counted as a Watchlist removal rather than a title removal. */
    suspend fun removeFromLibrary(itemId: Long, mediaType: UsageEvent.MediaType, wasOnWatchlist: Boolean): Written =
        write(
            network.removeFromLibrary(itemId),
            if (wasOnWatchlist) UsageEvent.watchlistRemoved(mediaType) else UsageEvent.titleRemoved(mediaType),
        ) { id -> PendingMutation.RemoveFromLibrary(id, itemId) }

    /** How many changes are still waiting, for the UI to show honestly. */
    fun pendingCount(): Int = queue.pending().size

    /**
     * Sends whatever is queued.
     *
     * Called when the app comes to the foreground and after a successful call
     * proves the network is back, not on a timer -- a timer would either be too
     * slow to feel immediate or too fast to be polite.
     */
    suspend fun sync(): SyncEngine.Outcome = sync.sync()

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
    }

    /** Long enough that two phones cannot collide, short enough for the field. */
    private fun newClientRef(): String = java.util.UUID.randomUUID().toString()

    private fun <T> cached(key: String, serializer: KSerializer<T>): T? =
        // No maxAge: a library the user last saw a week ago still beats an
        // empty screen on a train, and the UI says how old it is.
        cache.get(key, serializer)?.value

    private fun write(
        result: ApiResult<*>,
        usage: UsageEvent? = null,
        build: (Long) -> PendingMutation,
    ): Written = write(result, listOfNotNull(usage), build)

    private fun write(
        result: ApiResult<*>,
        usage: List<UsageEvent>,
        build: (Long) -> PendingMutation,
    ): Written =
        when (result) {
            is ApiResult.Success -> {
                onWrite()
                usage.forEach(onUsage)
                Written.Sent
            }
            is ApiResult.Failure.Offline -> {
                queue.enqueue(build)
                onWrite()
                usage.forEach(onUsage)
                Written.Queued
            }
            // Anything the server actually answered is a real failure. Queueing
            // a rejected change would replay it later and reject it again, and
            // nothing local changed, so nothing needs redrawing.
            is ApiResult.Failure -> Written.Failed(result)
        }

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

/** The server's largest page of the library. */
private const val LIBRARY_PAGE_SIZE = 100

/** How many pages of it are read: 5,000 titles, well past any import seen so far. */
private const val LIBRARY_MAX_PAGES = 50
