package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.LogMovieWatched
import dev.huelin.watchguru.api.models.ReviewWatch
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.PendingMutation
import dev.huelin.watchguru.data.offline.RecentMarks
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.data.offline.SyncEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
 * waits: while anything waits, a new change joins the queue behind it and the
 * queue is sent in order. A status set once the signal is back would
 * otherwise be undone by the older one from the tunnel, replayed after it.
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
    /**
     * Where the queue is sent when a change has joined it and nobody is
     * waiting for the outcome. It outlives every screen: the change is on
     * disk, the user was told so, and sending it is no longer their concern.
     */
    private val background: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {

    /** Marks the server took a moment ago, which a list in hand may not know of. */
    private val recent = RecentMarks(clock)

    private val engine = SyncEngine(queue, clock) { mutation ->
        // Signed out since this run began: what it read from the queue was
        // the previous user's, and must not go out under the next one's name.
        // Asked again after the answer, too: the queue is someone else's by
        // then, and nothing in it is this run's to remove.
        val result = if (generation == running) patient { replay(mutation) } else ApiResult.Failure.Offline
        when {
            generation != running -> ApiResult.Failure.Offline
            else -> result.also {
                if (it.arrived) {
                    accepted(mutation)
                    keptLibraryChanged(mutation)
                }
            }
        }
    }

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

    private val _lost = MutableStateFlow(queue.lost())

    /**
     * Changes the server would not take and the user has not been told about
     * yet: refused outright, or given up after a day of server failures.
     * Rare, and never silent: something they did is not going to happen.
     * Kept with the queue, so a run nobody was watching is still told.
     */
    val lost: StateFlow<Int> = _lost.asStateFlow()

    /**
     * The changes that wait, oldest first, for a screen that shows them
     * before the server does (#413).
     */
    fun waiting(): List<PendingMutation> = queue.pending()

    /** The user has been told. */
    fun lostShown() {
        queue.lostShown()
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
    ): ApiResult<List<WatchlistItemResponse>> = libraryRead(status).map { it.items }

    /**
     * The library as a screen shows it.
     *
     * @property keptCopy the server could not be reached, so this is the list
     *   as last seen (#439): good to show, and still to be asked for
     */
    data class LibraryRead(val items: List<WatchlistItemResponse>, val keptCopy: Boolean)

    /** [library], and whether it is only the copy from last time. */
    suspend fun libraryRead(
        status: WatchlistControllerApi.StatusListWatchlist? = null,
    ): ApiResult<LibraryRead> {
        val known = synchronized(snapshots) {
            libraryReads += 1
            libraryChanges.size
        }
        try {
            return libraryRead(status, known)
        } finally {
            synchronized(snapshots) {
                libraryReads -= 1
                if (libraryReads == 0) libraryChanges.clear()
            }
        }
    }

    private suspend fun libraryRead(
        status: WatchlistControllerApi.StatusListWatchlist?,
        known: Int,
    ): ApiResult<LibraryRead> {
        val started = generation
        // Read before the list as well: a change sent while the pages were on
        // their way is in the queue no more, and perhaps not in the list.
        val waiting = queue.pending()
        val result = everyPage(LIBRARY_PAGE_SIZE, LIBRARY_MAX_PAGES, WatchlistItemResponse::id) { page ->
            network.library(status, page, LIBRARY_PAGE_SIZE)
        }
        if (result is ApiResult.Success) {
            if (generation == started) serverAnswered()
            // Only the unfiltered list is worth caching: it is what the app
            // opens on, and caching every filter would store several
            // overlapping copies of the same rows.
            // A change the server took while the pages were on their way may
            // not be in them. Looked up and kept in one step with
            // [keptLibraryChanged], as for Up Next.
            val items = withContext(io) {
                synchronized(snapshots) {
                    val items = changed(result.value, libraryChanges.drop(known))
                    if (status == null) {
                        keep(started, SnapshotCache.LIBRARY, ListSerializer(WatchlistItemResponse.serializer()), items)
                    }
                    items
                }
            }
            return ApiResult.Success(LibraryRead(withWaiting(items, waiting, status), keptCopy = false))
        }
        if (result is ApiResult.Failure.Offline && status == null) {
            keptLibrary(waiting)?.let { return ApiResult.Success(LibraryRead(it, keptCopy = true)) }
        }
        return result as ApiResult.Failure
    }

    /**
     * How many reads of the library are under way, and the changes to it the
     * server has taken since the first of them began (#439). Under the lock
     * of [snapshots].
     */
    private var libraryReads = 0
    private val libraryChanges = mutableListOf<PendingMutation>()

    /** The whole library as it was last seen, with the changes that wait in it; null when there is no copy. */
    suspend fun keptLibrary(waiting: List<PendingMutation> = queue.pending()): List<WatchlistItemResponse>? =
        withContext(io) { cached(SnapshotCache.LIBRARY, ListSerializer(WatchlistItemResponse.serializer())) }
            ?.let { withWaiting(it, waiting, null) }

    /**
     * The library with the changes that wait already in it (#413): without
     * them a title removed on the train was back on the next visit to the
     * Library, and a status set there had gone back.
     *
     * Only what the user changed about an entry. How far they are through a
     * series is counted by the server and follows once it has the marks.
     */
    private fun withWaiting(
        items: List<WatchlistItemResponse>,
        before: List<PendingMutation>,
        filter: WatchlistControllerApi.StatusListWatchlist?,
    ): List<WatchlistItemResponse> {
        val waiting = (before + queue.pending()).distinct()
        return changed(items, waiting).filter { filter == null || filter.value == it.status.value }
    }

    /** The library with these [changes] made to it. */
    private fun changed(
        items: List<WatchlistItemResponse>,
        changes: List<PendingMutation>,
    ): List<WatchlistItemResponse> {
        if (changes.isEmpty()) return items
        val removed = changes.filterIsInstance<PendingMutation.RemoveFromLibrary>().mapTo(HashSet()) { it.itemId }
        val updates = changes.filterIsInstance<PendingMutation.UpdateLibraryItem>().groupBy { it.itemId }
        return items.filterNot { it.id in removed }.map { item ->
            updates[item.id].orEmpty().fold(item) { entry, update ->
                entry.copy(
                    status = update.status
                        ?.let { name -> WatchlistItemResponse.Status.entries.firstOrNull { it.name == name } }
                        ?: entry.status,
                    userRating = if (update.clearRating == true) null else update.rating?.toBigDecimal() ?: entry.userRating,
                )
            }
        }
    }

    /**
     * The server has taken a change to the library: made in the kept copy
     * too, or a title taken out would be back the next time that is shown
     * (#439). Off the main thread, since the copy is all of the library.
     */
    private suspend fun keptLibraryChanged(change: PendingMutation) {
        if (change !is PendingMutation.RemoveFromLibrary && change !is PendingMutation.UpdateLibraryItem) return
        withContext(io) {
            synchronized(snapshots) {
                if (libraryReads > 0) libraryChanges += change
                cache.amend(SnapshotCache.LIBRARY, ListSerializer(WatchlistItemResponse.serializer())) {
                    changed(it, listOf(change))
                }
                if (change is PendingMutation.UpdateLibraryItem && change.takesOffUpNext) {
                    cache.amend(SnapshotCache.UP_NEXT, ListSerializer(UpNextResponse.serializer())) { cards ->
                        cards.filterNot { it.libraryItemId == change.itemId }
                    }
                }
            }
        }
    }

    suspend fun upNext(limit: Int = UP_NEXT_LIMIT): ApiResult<List<UpNextResponse>> {
        val result = upNextNow(limit)
        if (result is ApiResult.Failure.Offline) keptUpNext()?.let { return ApiResult.Success(it) }
        return result
    }

    /**
     * Up Next as it was last seen, less what a waiting mark has dealt with;
     * null when there is no copy. The home screen widget shows it through a
     * failure of any kind (#417): nobody can press Retry there, so the
     * alternative is an apology that stays for hours.
     */
    fun keptUpNext(): List<UpNextResponse>? =
        cached(SnapshotCache.UP_NEXT, ListSerializer(UpNextResponse.serializer()))?.let { withoutWaiting(it) }

    /** [keptUpNext] for a screen: read off the main thread. */
    suspend fun lastUpNext(): List<UpNextResponse>? = withContext(io) { keptUpNext() }

    /** Up Next from the server, or the failure to get it. */
    suspend fun upNextNow(limit: Int = UP_NEXT_LIMIT): ApiResult<List<UpNextResponse>> {
        val started = generation
        val asked = recent.moment()
        val result = network.upNext(limit)
        if (result is ApiResult.Success) {
            if (generation == started) serverAnswered()
            // What waits is read first. A mark leaves the queue only after
            // it has been noted as accepted, so read in this order it is in
            // one of the two, never in neither.
            val waiting = queue.pending()
            // A mark the server took while this list was on its way may not
            // be in it: the list was perhaps made first. Looked up and kept
            // in one step with [accepted], so a mark is either seen here or
            // corrects what is kept here, never neither.
            val current = synchronized(snapshots) {
                val current = recent.without(
                    asked, result.value, UpNextResponse::titleId, UpNextResponse::nextEpisodeId,
                )
                if (generation == started) {
                    cache.put(SnapshotCache.UP_NEXT, ListSerializer(UpNextResponse.serializer()), current)
                }
                current
            }
            return ApiResult.Success(withoutWaiting(current, waiting))
        }
        return result
    }

    /**
     * Up Next without what a waiting mark has dealt with (#412).
     *
     * The server does not know about those marks yet, and the last snapshot
     * is older still, so both go on offering an episode the user has already
     * marked. Tapping it again was how a tunnel turned into rewatches. For a
     * mark of one episode that is the card offering that episode; for a
     * catch-up or a whole season it is the series' card whatever it offers,
     * since the episode it shows is nearly always one the mark covers. Which
     * episode comes next only the server can say, so the card goes and comes
     * back with the next episode once the mark has been sent.
     */
    private fun withoutWaiting(
        entries: List<UpNextResponse>,
        pending: List<PendingMutation> = queue.pending(),
    ): List<UpNextResponse> {
        val waiting = pending.mapNotNull { it.watched }
        // Put on hold or dropped, which the server does not know yet either.
        val setAside = pending.filterIsInstance<PendingMutation.UpdateLibraryItem>()
            .filter { it.takesOffUpNext }.map { it.itemId }
        if (waiting.isEmpty() && setAside.isEmpty()) return entries
        return entries.filterNot { card ->
            card.libraryItemId in setAside || waiting.any { it.covers(card.titleId, card.nextEpisodeId) }
        }
    }

    /**
     * The server has taken a change, sent just now or from the queue.
     *
     * For a mark, the lists made before it are now wrong about that series:
     * the one kept for a day without signal is corrected, and one still on
     * its way is corrected when it arrives.
     */
    private fun accepted(mutation: PendingMutation) {
        val watched = mutation.watched ?: return
        val viewing = (mutation as? PendingMutation.MarkEpisodeWatched)?.let { mark ->
            mark.clientRef?.let { RecentMarks.Viewing(it, Instant.ofEpochSecond(mark.watchedAtEpochSecond)) }
        }
        synchronized(snapshots) {
            recent.accepted(watched, viewing)
            cache.amend(SnapshotCache.UP_NEXT, ListSerializer(UpNextResponse.serializer())) { cards ->
                cards.filterNot { watched.covers(it.titleId, it.nextEpisodeId) }
            }
        }
    }

    /**
     * The release calendar between two days, for the Coming up widget (#281).
     * What it says is kept, for [keptComingUp].
     */
    suspend fun comingUpNow(from: LocalDate, to: LocalDate): ApiResult<List<ComingUpResponse>> {
        val started = generation
        val result = network.comingUp(from, to)
        if (result is ApiResult.Success) {
            keep(started, SnapshotCache.COMING_UP, ListSerializer(ComingUpResponse.serializer()), result.value)
        }
        return result
    }

    /**
     * The calendar as it was last read, so a phone without signal still shows
     * the week ahead; null when there is no copy. The widget drops the days
     * that have passed.
     */
    fun keptComingUp(): List<ComingUpResponse>? =
        cached(SnapshotCache.COMING_UP, ListSerializer(ComingUpResponse.serializer()))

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
        marks.merge(titleId, 1, Int::plus)
        // Minted here, before the first attempt, and reused by every replay of
        // it: a reference made at send time would be a new one each try, which
        // is the same as having none.
        var viewing = RecentMarks.Viewing(newClientRef(), clock())
        // Asked when the change is sent or queued, not now: by then this may
        // have waited its turn behind the very mark it repeats. An episode
        // the server took a moment ago, tapped again on a card that still
        // offered it, is that same viewing and is sent under its reference,
        // so the server answers with the viewing it has (#412). A mark that
        // still waits is handled by the queue, which keeps the first.
        val settle = { viewing = recent.viewingOf(episodeId) ?: viewing }
        return write(
            UsageEvent.episodeWatched(source),
            build = { id ->
                settle()
                PendingMutation.MarkEpisodeWatched(
                    id = id,
                    episodeId = episodeId,
                    titleId = titleId,
                    watchedAtEpochSecond = viewing.watchedAt.epochSecond,
                    clientRef = viewing.clientRef,
                )
            },
        ) {
            settle()
            val sent = viewing
            network.markEpisodeWatched(
                LogEpisodeWatched(
                    clientRef = sent.clientRef,
                    episodeId = episodeId,
                    watchedAt = sent.watchedAt.atOffset(ZoneOffset.UTC),
                )
            ).also { result ->
                if (result.arrived) {
                    accepted(
                        PendingMutation.MarkEpisodeWatched(
                            id = 0,
                            episodeId = episodeId,
                            titleId = titleId,
                            watchedAtEpochSecond = sent.watchedAt.epochSecond,
                            clientRef = sent.clientRef,
                        )
                    )
                }
                if (result is ApiResult.Success) onSent(result.value.id)
            }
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

    /** The user says that they have not watched the episode. The undo of a mark is [takeBack]. */
    suspend fun unmarkEpisode(episodeId: Long): Written {
        // Whatever comes of it, the user has said this viewing is not one:
        // the next mark of the episode is a new viewing.
        recent.forget(episodeId)
        return write(
            UsageEvent.EPISODE_UNWATCHED,
            build = { id -> PendingMutation.UnmarkEpisode(id, episodeId) },
        ) { network.unmarkEpisode(episodeId) }
    }

    /**
     * What a log sheet still held when it closed (#439): a rating, a mood and
     * a note on the latest viewing of the episode. Kept like any other change
     * when it cannot be sent, since the sheet is no longer there to say so.
     */
    suspend fun reviewEpisode(episodeId: Long, review: ReviewWatch): Written = write(
        null,
        build = { id ->
            PendingMutation.ReviewEpisode(id, episodeId, review.rating, review.mood?.name, review.note)
        },
    ) { network.reviewEpisodeWatch(episodeId, review) }

    /** [reviewEpisode] for a screen that is going away and cannot wait for it. */
    fun reviewEpisodeLater(episodeId: Long, review: ReviewWatch) {
        background.launch { reviewEpisode(episodeId, review) }
    }

    /**
     * Several episodes unticked, and perhaps a status put back: one change to
     * whoever makes it (#415), and one turn here. Sent one by one, each with a
     * turn of its own, a tap made meanwhile slipped in between and the rest
     * then went over it.
     *
     * Once the connection goes, what is left waits in the queue together. The
     * first refusal ends it.
     *
     * @param episodeIds in the order they are sent
     * @param undo whether this takes back marks made a moment ago, rather than
     *   saying that the episodes were not watched
     * @param status the library entry and what it goes back to, sent last
     * @param usage reported once, if any of it was done
     */
    suspend fun takeBack(
        episodeIds: List<Long>,
        undo: Boolean,
        status: Pair<Long, UpdateWatchlistItem.Status>? = null,
        usage: UsageEvent? = null,
    ): Together = withContext(NonCancellable) {
        val user = generation
        val steps: List<(Long) -> PendingMutation> =
            episodeIds.map { episode -> { id: Long -> PendingMutation.UnmarkEpisode(id, episode, undo) } } +
                listOfNotNull(
                    status?.let { (item, name) ->
                        { id: Long -> PendingMutation.UpdateLibraryItem(id, item, name.name, rating = null, clearRating = null) }
                    },
                )
        // Whatever comes of it, these viewings are none, as in [unmarkEpisode].
        episodeIds.forEach(recent::forget)
        val outcome = if (queue.pending().isNotEmpty()) {
            together(steps, 0, queued(user, emptyList(), steps, sendSoon = true))
        } else {
            turn.withLock { together(user, steps) }
        }
        if (outcome.done > 0) usage?.let(onUsage)
        outcome
    }

    private suspend fun together(user: Int, steps: List<(Long) -> PendingMutation>): Together {
        if (queue.pending().isNotEmpty()) {
            return together(steps, 0, queued(user, emptyList(), steps, sendSoon = true))
        }
        for ((done, step) in steps.withIndex()) {
            if (generation != user) return Together(done, SIGNED_OUT)
            val result = patient { replay(step(0)) }
            when {
                result.arrived -> Unit
                result is ApiResult.Failure.Offline ->
                    return together(steps, done, queued(user, emptyList(), steps.drop(done), sendSoon = false))
                else -> {
                    if (done > 0) onWrite()
                    return Together(done, Written.Failed(result as ApiResult.Failure))
                }
            }
        }
        onWrite()
        return Together(steps.size, Written.Sent)
    }

    /** All of them, unless whoever made them had signed out: then only those [sent]. */
    private fun together(steps: List<*>, sent: Int, queued: Written) =
        Together(if (queued is Written.Failed) sent else steps.size, queued)

    /**
     * How often a status has been chosen for a library entry, or it was
     * removed, on any screen and from the tap on. An undo that puts a status
     * back does not go over one chosen since (#415).
     */
    fun statusesAsked(itemId: Long): Int = statuses[itemId] ?: 0

    /** A status chosen without this repository, as Search does it. */
    fun statusChosen(itemId: Long) {
        statuses.merge(itemId, 1, Int::plus)
    }

    /**
     * How often episodes of this title have been marked, on any screen. A
     * mark takes up a series that was on hold, so an undo of an older one
     * does not put On hold back (#415).
     */
    fun marksMade(titleId: Long): Int = marks[titleId] ?: 0

    private val statuses = ConcurrentHashMap<Long, Int>()
    private val marks = ConcurrentHashMap<Long, Int>()

    /**
     * How several changes made as one went.
     *
     * @param done how many of them the server has or the queue holds, from
     *   the first on; none of them when [written] says that nobody is signed
     *   in any more
     */
    data class Together(val done: Int, val written: Written)

    /**
     * Takes back one viewing by its history entry, as the app's own Undo does:
     * unmarking the episode would erase earlier viewings of it too.
     *
     * Not queued. An undo that arrives hours later is not one, and the entry
     * can be deleted in History at any time.
     */
    suspend fun undoMark(eventId: Long, episodeId: Long): ApiResult<Unit> =
        withContext(NonCancellable) {
            network.deleteWatchEvent(eventId, undo = true).also {
                if (it is ApiResult.Success) {
                    // The next mark of the episode is a new viewing.
                    recent.forget(episodeId)
                    onWrite()
                }
            }
        }

    /** @param titleId the series, so Up Next can leave it out while this waits. */
    suspend fun markWatchedUpTo(episodeId: Long, titleId: Long): Written {
        marks.merge(titleId, 1, Int::plus)
        val markedAt = clock()
        return write(
            UsageEvent.EPISODES_CAUGHT_UP,
            build = { id -> PendingMutation.MarkWatchedUpTo(id, episodeId, titleId, markedAt.epochSecond) },
        ) {
            network.markWatchedUpTo(episodeId, markedAt)
                .also { if (it.arrived) accepted(PendingMutation.MarkWatchedUpTo(0, episodeId, titleId)) }
        }
    }

    suspend fun markSeasonWatched(titleId: Long, seasonNumber: Int): Written {
        marks.merge(titleId, 1, Int::plus)
        val markedAt = clock()
        return write(
            UsageEvent.SEASON_WATCHED,
            build = { id -> PendingMutation.MarkSeasonWatched(id, titleId, seasonNumber, markedAt.epochSecond) },
        ) {
            network.markSeasonWatched(titleId, seasonNumber, markedAt)
                .also { if (it.arrived) accepted(PendingMutation.MarkSeasonWatched(0, titleId, seasonNumber)) }
        }
    }

    /** @param source where the add was made, for analytics. */
    suspend fun addToLibrary(request: AddToWatchlist, source: UsageEvent.AddSource): Written {
        // A kind this build does not know (#438): the server would refuse it, now or from the queue.
        if (request.titleType == AddToWatchlist.TitleType.unknown_default_open_api) {
            return Written.Failed(ApiResult.Failure.Unexpected(null, "unknown title type"))
        }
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
    ): Written {
        if (update.status != null) statuses.merge(itemId, 1, Int::plus)
        return write(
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
    }

    /** @param wasOnWatchlist counted as a Watchlist removal rather than a title removal. */
    suspend fun removeFromLibrary(itemId: Long, mediaType: UsageEvent.MediaType, wasOnWatchlist: Boolean): Written {
        statuses.merge(itemId, 1, Int::plus)
        return write(
            if (wasOnWatchlist) UsageEvent.watchlistRemoved(mediaType) else UsageEvent.titleRemoved(mediaType),
            build = { id -> PendingMutation.RemoveFromLibrary(id, itemId) },
        ) { network.removeFromLibrary(itemId) }
    }

    /**
     * Sends whatever is queued.
     *
     * Called when the app comes to the foreground, when the network comes
     * back, when a change has joined others that wait, and when a list that
     * loaded has shown that there is a connection. Not on a timer --
     * a timer would either be too slow to feel immediate or too fast to be
     * polite.
     */
    suspend fun sync(): SyncEngine.Outcome = turn.withLock { drain() }

    /** One run through the queue. Only ever called by whoever holds [turn]. */
    private suspend fun drain(): SyncEngine.Outcome {
        running = generation
        val outcome = engine.sync()
        _pending.value = queue.pending().size
        if (outcome.lost > 0) _lost.value = synchronized(snapshots) {
            // Not after a sign-out: the count would be the next user's to read.
            if (generation == running) queue.addLost(outcome.lost) else 0
        }
        onSynced(outcome)
        return outcome
    }

    /** The user the run in progress began for; see [generation]. */
    @Volatile
    private var running = 0

    private val kicked = AtomicBoolean(false)

    /**
     * Sends the queue soon, for a change that has just joined it.
     *
     * One run on its way is enough, however many changes join meanwhile: it
     * takes whatever the queue holds when its turn comes. From then on a new
     * change asks for a run of its own, since the one at work may already be
     * past the place where it would have seen it.
     */
    private fun kick() {
        if (!kicked.compareAndSet(false, true)) return
        background.launch {
            turn.withLock {
                kicked.set(false)
                drain()
            }
        }
    }

    /**
     * A list has come from the server, so there is a connection: what waits
     * goes out now, not at the next return to the app (#533). A change that
     * got no answer is queued without a run of its own, and somebody who
     * stays and only reads would see it wait beside lists that load.
     *
     * Not while a change or a run is on its way. Nor for a change the server
     * has failed on: that one has its connection, and Up Next, read every two
     * minutes, would use up its tries in ten.
     */
    private fun serverAnswered() {
        if (turn.isLocked) return
        val next = queue.pending().firstOrNull() ?: return
        if (queue.attemptsOf(next.id) == null) kick()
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

    /**
     * Signing out must leave nothing of the previous user behind.
     *
     * That includes what is still under way (#412). A change that waits for
     * its turn or for an answer when the user signs out is not queued
     * afterwards, and a run through the queue sends nothing more: either
     * would otherwise reach the server under the next user's name.
     */
    fun clearLocalData() {
        synchronized(snapshots) {
            generation += 1
            cache.evict(SnapshotCache.LIBRARY)
            cache.evict(SnapshotCache.UP_NEXT)
            cache.evict(SnapshotCache.COMING_UP)
            queue.clear()
            recent.clear()
        }
        _pending.value = 0
        _lost.value = 0
    }

    /**
     * The session is over: what the home screen widgets last showed goes, so
     * that it cannot come back for whoever signs in next (#417). What waits
     * to be sent and the library stay for the same person's return.
     */
    fun dropWidgetLists() = synchronized(snapshots) {
        cache.evict(SnapshotCache.UP_NEXT)
        cache.evict(SnapshotCache.COMING_UP)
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
     * While other changes wait, this one joins them at once and the caller is
     * told it is kept: it is on disk before anything is asked of the network,
     * and the run that sends the queue takes it along. Only with nothing
     * waiting is it sent directly, so that a refusal can be shown on the
     * screen the change was made on.
     *
     * Not cancelled with its caller: a change is made on a screen, and the
     * screen may be gone a moment later (marked, then straight back to the
     * list). A change dropped half-way would be neither sent nor kept. It
     * always ends, since every call in it has a time limit.
     *
     * @param build the change as the queue keeps it, should it have to wait
     * @param send the call that makes it. Not made at all while older changes
     *   wait: this one then waits behind them.
     */
    private suspend fun write(
        usage: List<UsageEvent>,
        build: (Long) -> PendingMutation,
        send: suspend () -> ApiResult<*>,
    ): Written = withContext(NonCancellable) {
        val user = generation
        if (queue.pending().isNotEmpty()) return@withContext queued(user, usage, build, sendSoon = true)
        turn.withLock {
            // Whoever had the turn left something behind: the connection or
            // the server has just failed them, and this change is not tried
            // past theirs.
            if (queue.pending().isNotEmpty()) return@withLock queued(user, usage, build, sendSoon = true)
            if (generation != user) return@withLock SIGNED_OUT
            val result = patient(send)
            when {
                // Done, also when this version of the app cannot read what
                // the server said about it.
                result.arrived -> {
                    keptLibraryChanged(build(0))
                    onWrite()
                    usage.forEach(onUsage)
                    Written.Sent
                }
                // Just tried, so no run is asked for: it goes with the next
                // return of the network or of the app.
                result is ApiResult.Failure.Offline -> queued(user, usage, build, sendSoon = false)
                // Anything the server actually answered is a real failure.
                // Queueing a rejected change would replay it later and reject
                // it again, and nothing local changed, so nothing needs
                // redrawing.
                else -> Written.Failed(result as ApiResult.Failure)
            }
        }
    }

    /**
     * @param user who made the change, as [generation] was then: a change
     *   must not be kept for whoever signs in after them.
     * @param sendSoon whether to ask for a run through the queue
     */
    private fun queued(
        user: Int,
        usage: List<UsageEvent>,
        build: (Long) -> PendingMutation,
        sendSoon: Boolean,
    ): Written = queued(user, usage, listOf(build), sendSoon)

    private fun queued(
        user: Int,
        usage: List<UsageEvent>,
        builds: List<(Long) -> PendingMutation>,
        sendSoon: Boolean,
    ): Written {
        // Under the lock a sign-out clears the queue under, so the two cannot
        // cross.
        synchronized(snapshots) {
            if (generation == user) builds.forEach { queue.enqueue(it) } else null
        } ?: return SIGNED_OUT
        _pending.value = queue.pending().size
        onWrite()
        usage.forEach(onUsage)
        if (sendSoon) kick()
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
        is PendingMutation.UnmarkEpisode -> network.unmarkEpisode(mutation.episodeId, mutation.undo)
        is PendingMutation.ReviewEpisode -> network.reviewEpisodeWatch(
            mutation.episodeId,
            ReviewWatch(
                rating = mutation.rating,
                mood = mutation.mood?.let { runCatching { ReviewWatch.Mood.valueOf(it) }.getOrNull() },
                note = mutation.note,
            ),
        )
        is PendingMutation.MarkWatchedUpTo -> network.markWatchedUpTo(
            mutation.episodeId,
            mutation.watchedAtEpochSecond?.let(Instant::ofEpochSecond),
        )
        is PendingMutation.MarkSeasonWatched -> network.markSeasonWatched(
            mutation.titleId,
            mutation.seasonNumber,
            mutation.watchedAtEpochSecond?.let(Instant::ofEpochSecond),
        )
        is PendingMutation.AddToLibrary ->
            when (val type = runCatching { AddToWatchlist.TitleType.valueOf(mutation.titleType) }.getOrNull()) {
                // Written by a version that knew a type this one does not. It
                // will not be known on the next try either, so it is dropped
                // like a title the server does not have, and the user told.
                null -> ApiResult.Failure.NotFound
                else -> network.addToLibrary(
                    AddToWatchlist(
                        providerId = mutation.providerId,
                        titleType = type,
                        status = mutation.status?.let { runCatching { AddToWatchlist.Status.valueOf(it) }.getOrNull() },
                    )
                )
            }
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

/**
 * Whether the server has the change: it said so, or it answered with success
 * in words this version of the app cannot read.
 */
private val ApiResult<*>.arrived: Boolean
    get() = this is ApiResult.Success || (this is ApiResult.Failure.Unexpected && unreadable)

/** What a change made by someone who has since signed out comes to. */
private val SIGNED_OUT = OfflineRepository.Written.Failed(ApiResult.Failure.Unauthorised)

/** The server's largest page of the library. */
private const val LIBRARY_PAGE_SIZE = 100

/** How many pages of it are read: 5,000 titles, well past any import seen so far. */
private const val LIBRARY_MAX_PAGES = 50
