package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.AddToWatchlist
import dev.huelin.watchguru.api.models.BulkMarkResponse
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.MarkSeasonWatched
import dev.huelin.watchguru.api.models.MarkWatchedUpTo
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.OfflineRepository.Written
import dev.huelin.watchguru.data.offline.DataOwner
import dev.huelin.watchguru.data.offline.FileStore
import dev.huelin.watchguru.data.offline.InMemoryFileStore
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.PendingMutation
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.data.offline.SyncEngine
import dev.huelin.watchguru.di.NetworkModule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64

/**
 * Changes made without a signal, seen from the screens' side (#412).
 *
 * [dev.huelin.watchguru.data.offline.OfflineSyncTest] pins what the queue and
 * the engine do with one change. These pin what holds between changes: that
 * they reach the server in the order they were made, whichever of them had to
 * wait, and that a mark which waits is neither offered again nor sent as a
 * second viewing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineRepositoryTest {

    /** A server the test steers: what it answers, and what reached it, in order. */
    private class Server {
        var online = true

        /** Never answers at all: a connection that stalls. */
        var stalled = false

        /** Answers with success in words the app cannot read. */
        var unreadable = false

        /** When set, a change is held at the server until this is completed. */
        var held: CompletableDeferred<Unit>? = null

        /** The connection drops under the next change, once it has been let go. */
        var dropsNext = false

        /** The same for the Up Next list: asked for, and slow to arrive. */
        var listHeld: CompletableDeferred<Unit>? = null

        /** The server is up and cannot make the list. */
        var listFails = false

        /** The status for a call, by what it is. */
        var answer: (call: String) -> Int = { 200 }

        /** Every change that reached the server, as it would say it. */
        val calls = mutableListOf<String>()
        val undone = mutableListOf<Long>()
        val marks = mutableListOf<LogEpisodeWatched>()

        /** The time each catch-up and each season came with. */
        val rangeTimes = mutableListOf<OffsetDateTime?>()
        var upNext = emptyList<UpNextResponse>()

        /** How many series each reading of Up Next asked for. */
        val upNextLimits = mutableListOf<Int?>()
        var library = emptyList<WatchlistItemResponse>()

        /** How many changes were with the server at one moment, at most. */
        var mostAtOnce = 0
        private var atOnce = 0

        suspend fun <T> respond(call: String, body: () -> T): Response<T> {
            if (stalled) awaitCancellation()
            if (!online) throw IOException("no route to host")
            atOnce += 1
            mostAtOnce = maxOf(mostAtOnce, atOnce)
            try {
                held?.await()
            } finally {
                atOnce -= 1
            }
            if (dropsNext) {
                dropsNext = false
                throw IOException("connection reset")
            }
            calls += call
            val status = answer(call)
            return when {
                status !in 200..299 -> Response.error(status, "".toResponseBody("application/json".toMediaType()))
                unreadable -> {
                    // The server did the work first, then said so unreadably.
                    body()
                    throw SerializationException("unexpected token")
                }
                else -> Response.success(body())
            }
        }
    }

    private class History(private val server: Server) : WatchHistoryControllerApi by unused<WatchHistoryControllerApi>() {
        override suspend fun logEpisodeWatched(logEpisodeWatched: LogEpisodeWatched): Response<WatchEventResponse> =
            server.respond("mark ${logEpisodeWatched.episodeId}") {
                server.marks += logEpisodeWatched
                WatchEventResponse(
                    id = server.marks.size.toLong(),
                    primaryTitle = "A series",
                    rewatch = false,
                    titleId = 9,
                    watchedAt = logEpisodeWatched.watchedAt ?: OffsetDateTime.parse("2026-01-01T12:00:00Z"),
                )
            }

        override suspend fun unmarkEpisode(episodeId: Long, undo: Boolean?): Response<Unit> =
            server.respond("unmark $episodeId") { if (undo == true) server.undone += episodeId }

        override suspend fun deleteWatchEvent(eventId: Long, undo: Boolean?): Response<Unit> =
            server.respond("delete $eventId") { if (undo == true) server.undone += eventId }

        override suspend fun markWatchedUpTo(markWatchedUpTo: MarkWatchedUpTo): Response<BulkMarkResponse> =
            server.respond("up to ${markWatchedUpTo.episodeId}") {
                server.rangeTimes += markWatchedUpTo.watchedAt
                bulk()
            }

        override suspend fun markSeasonWatched(markSeasonWatched: MarkSeasonWatched): Response<BulkMarkResponse> =
            server.respond("season ${markSeasonWatched.titleId}/${markSeasonWatched.seasonNumber}") {
                server.rangeTimes += markSeasonWatched.watchedAt
                bulk()
            }

        override suspend fun getUpNext(limit: Int?): Response<List<UpNextResponse>> {
            // A read: not one of the changes whose order is under test.
            if (!server.online) throw IOException("no route to host")
            server.upNextLimits += limit
            // What the server knew when it was asked, however late it arrives.
            val answer = server.upNext
            server.listHeld?.await()
            if (server.listFails) {
                return Response.error(503, "".toResponseBody("application/json".toMediaType()))
            }
            return Response.success(answer)
        }
    }

    private class Watchlist(private val server: Server) : WatchlistControllerApi by unused<WatchlistControllerApi>() {
        override suspend fun updateWatchlistItem(
            itemId: Long,
            updateWatchlistItem: UpdateWatchlistItem,
        ): Response<WatchlistItemResponse> {
            val said = listOfNotNull(
                updateWatchlistItem.status?.name,
                updateWatchlistItem.rating?.let { "rated ${it.toInt()}" },
            ).joinToString(" ")
            return server.respond("update $itemId $said") { item(itemId) }
        }

        override suspend fun removeFromWatchlist(itemId: Long): Response<Unit> =
            server.respond("remove $itemId") { }

        override suspend fun listWatchlist(
            status: WatchlistControllerApi.StatusListWatchlist?,
            page: Int?,
            size: Int?,
        ): Response<List<WatchlistItemResponse>> {
            if (!server.online) throw IOException("no route to host")
            val answer = server.library.filter { status == null || it.status.value == status.value }
            server.listHeld?.await()
            return Response.success(answer)
        }
    }

    private val json = NetworkModule.json()
    private var now = Instant.parse("2026-01-01T12:00:00Z")
    private val server = Server()
    private val files = InMemoryFileStore()
    private val queue = MutationQueue(files, json)
    private val outcomes = mutableListOf<SyncEngine.Outcome>()

    /**
     * The test's clock, also for what the repository sends by itself once a
     * change has joined the queue: [advanceUntilIdle] lets that run happen.
     */
    private val scope = TestScope()

    private fun test(body: suspend TestScope.() -> Unit) = scope.runTest { body() }

    private fun newRepository() = OfflineRepository(
        network = WatchGuruRepository(
            titles = unused(),
            watchlist = Watchlist(server),
            history = History(server),
            me = unused(),
            servers = unused(),
            streaming = unused(),
            trakt = unused(),
            plex = unused(),
            imports = unused(),
            notifications = unused(),
            io = Dispatchers.Unconfined,
        ),
        cache = SnapshotCache(files, json),
        queue = queue,
        clock = { now },
        io = Dispatchers.Unconfined,
        onSynced = { outcomes += it },
        background = CoroutineScope(StandardTestDispatcher(scope.testScheduler)),
    )

    private val repository = newRepository()

    private suspend fun mark(episodeId: Long) =
        repository.markEpisodeWatched(episodeId, titleId = 9, source = UsageEvent.EpisodeSource.UP_NEXT)

    // MARK: - In the order they were made

    @Test
    fun `a title of a kind this build does not know is neither sent nor queued`() = test {
        val request = AddToWatchlist(providerId = 7, titleType = AddToWatchlist.TitleType.unknown_default_open_api)
        server.online = false

        assertTrue(newRepository().addToLibrary(request, UsageEvent.AddSource.FRIEND) is Written.Failed)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `what waits is sent before a new change`() = test {
        // The status set once the signal is back used to go out at once, and
        // the older one from the tunnel after it, on the next return to the
        // app: the server ended on the older one.
        server.online = false
        assertEquals(Written.Queued, repository.unmarkEpisode(1))
        assertEquals(Written.Queued, repository.unmarkEpisode(2))

        // It joins the two that wait, and the queue goes out in order.
        server.online = true
        assertEquals(Written.Queued, repository.unmarkEpisode(3))
        advanceUntilIdle()

        assertEquals(listOf("unmark 1", "unmark 2", "unmark 3"), server.calls)
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `a new change waits behind what cannot be sent yet`() = test {
        server.online = false
        repository.unmarkEpisode(1)

        // The signal is back, and the server fails on the change that waits.
        server.online = true
        server.answer = { call -> if (call == "unmark 1") 500 else 200 }
        val written = repository.unmarkEpisode(2)
        advanceUntilIdle()

        // Not sent past it: queued behind it, and the user is told it is kept.
        assertEquals(Written.Queued, written)
        assertEquals(listOf("unmark 1"), server.calls)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })
        assertEquals(2, repository.pending.value)

        // The server recovers: both go, oldest first.
        server.answer = { 200 }
        repository.sync()
        assertEquals(listOf("unmark 1", "unmark 1", "unmark 2"), server.calls)
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `two changes made at once reach the server one at a time, in the order they were made`() = test {
        // Both screens ask at the same moment and the first answer is slow.
        // Sent side by side, the second could land first.
        server.held = CompletableDeferred()
        val first = async { repository.unmarkEpisode(1) }
        runCurrent()
        val second = async { repository.unmarkEpisode(2) }
        runCurrent()

        server.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(Written.Sent, first.await())
        assertEquals(Written.Sent, second.await())
        assertEquals(listOf("unmark 1", "unmark 2"), server.calls)
        assertEquals(1, server.mostAtOnce)
    }

    @Test
    fun `a change that waited its turn behind one that could not be sent is not sent past it`() = test {
        // Two changes at once, with nothing waiting. The connection drops
        // under the first and is back for the second: sent then, the second
        // would land before the first, which only goes out with the queue.
        server.held = CompletableDeferred()
        server.dropsNext = true
        val first = async { repository.unmarkEpisode(1) }
        runCurrent()
        val second = async { repository.unmarkEpisode(2) }
        runCurrent()

        server.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(Written.Queued, first.await())
        assertEquals(Written.Queued, second.await())
        // The run the second one asked for has sent both, in order.
        assertEquals(listOf("unmark 1", "unmark 2"), server.calls)
        assertEquals(1, server.mostAtOnce)
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `a change made while the queue is being sent is not sent beside it`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        server.online = true
        server.held = CompletableDeferred()
        val run = async { repository.sync() }
        runCurrent()

        // The run is at the server with the first change. The new one joins
        // the queue and the same run takes it along.
        assertEquals(Written.Queued, repository.unmarkEpisode(2))
        server.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, run.await().sent)
        assertEquals(listOf("unmark 1", "unmark 2"), server.calls)
        assertEquals(1, server.mostAtOnce)
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `a change that is refused with nothing waiting is told to the screen, not queued`() = test {
        server.answer = { 422 }

        val written = repository.unmarkEpisode(1)

        assertTrue(written is Written.Failed)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a change the server made and answered unreadably is done`() = test {
        // Only this version of the app cannot read what came back. Shown as
        // a failure, the user made the change a second time.
        server.unreadable = true

        assertEquals(Written.Sent, repository.unmarkEpisode(1))

        assertEquals(listOf("unmark 1"), server.calls)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a rating made in the tunnel and the status after it arrive as one change`() = test {
        server.online = false
        repository.updateLibraryItem(7, UpdateWatchlistItem(rating = 8.toBigDecimal()))
        repository.updateLibraryItem(7, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.COMPLETED))

        server.online = true
        repository.sync()

        assertEquals(listOf("update 7 COMPLETED rated 8"), server.calls)
    }

    // MARK: - One viewing, however often it is tapped

    @Test
    fun `an episode marked again while its mark waits is one viewing`() = test {
        // The card still offered it, or the widget did. Sent as two marks
        // with two references and two times, the server filed a viewing and
        // a rewatch.
        server.online = false
        mark(5)
        now = now.plus(Duration.ofMinutes(40))
        mark(5)

        val waiting = queue.pending().single() as PendingMutation.MarkEpisodeWatched
        assertEquals(Instant.parse("2026-01-01T12:00:00Z").epochSecond, waiting.watchedAtEpochSecond)

        server.online = true
        repository.sync()

        val sent = server.marks.single()
        assertNotNull(sent.clientRef)
        assertEquals(Instant.parse("2026-01-01T12:00:00Z").atOffset(ZoneOffset.UTC), sent.watchedAt)
    }

    @Test
    fun `an episode marked again once the signal is back is still one viewing`() = test {
        server.online = false
        mark(5)

        // Back online, and tapped again before anything was sent: the tap
        // is the mark that waits, and that one goes out, once.
        server.online = true
        now = now.plus(Duration.ofMinutes(40))
        assertEquals(Written.Queued, mark(5))
        advanceUntilIdle()

        val sent = server.marks.single()
        assertEquals(Instant.parse("2026-01-01T12:00:00Z").atOffset(ZoneOffset.UTC), sent.watchedAt)
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `an episode tapped again while its mark is on its way is one viewing`() = test {
        // The first tap is with the server and nothing of it is in the queue
        // yet. The second waits its turn, and by then the first is done.
        server.held = CompletableDeferred()
        val first = async { mark(5) }
        runCurrent()
        now = now.plusSeconds(3)
        val second = async { mark(5) }
        runCurrent()

        server.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(Written.Sent, first.await())
        assertEquals(Written.Sent, second.await())
        // Asked twice, under one reference and one time: the server answers
        // the second with the viewing it filed for the first.
        assertEquals(2, server.marks.size)
        assertEquals(1, server.marks.map { it.clientRef }.distinct().size)
        assertEquals(1, server.marks.map { it.watchedAt }.distinct().size)
    }

    @Test
    fun `an episode tapped again while its mark gets no answer is one viewing`() = test {
        server.stalled = true
        val first = async { mark(5) }
        runCurrent()
        val second = async { mark(5) }
        advanceUntilIdle()

        // The first gave up waiting and is kept; the second is that mark.
        assertEquals(Written.Queued, first.await())
        assertEquals(Written.Queued, second.await())
        assertEquals(1, queue.pending().size)
    }

    @Test
    fun `an episode tapped again just after its mark was sent is the same viewing`() = test {
        // On a card that had not moved on yet. Nothing waits any more, so
        // only the memory of what was just sent can tell.
        assertEquals(Written.Sent, mark(5))
        now = now.plusSeconds(20)
        assertEquals(Written.Sent, mark(5))

        assertEquals(1, server.marks.map { it.clientRef }.distinct().size)
        assertEquals(1, server.marks.map { it.watchedAt }.distinct().size)
    }

    @Test
    fun `an episode tapped again while other changes wait is queued as the same viewing`() = test {
        assertEquals(Written.Sent, mark(5))
        server.online = false
        repository.unmarkEpisode(1)
        now = now.plusSeconds(20)

        // Joins the queue behind the unmark, under the reference and the
        // time the server already has.
        assertEquals(Written.Queued, mark(5))

        val waiting = queue.pending().filterIsInstance<PendingMutation.MarkEpisodeWatched>().single()
        assertEquals(server.marks.single().clientRef, waiting.clientRef)
        assertEquals(server.marks.single().watchedAt?.toEpochSecond(), waiting.watchedAtEpochSecond)
    }

    @Test
    fun `the next person's mark of the same episode is a viewing of their own`() = test {
        assertEquals(Written.Sent, mark(5))

        repository.clearLocalData()
        now = now.plusSeconds(20)
        assertEquals(Written.Sent, mark(5))

        assertEquals(2, server.marks.map { it.clientRef }.distinct().size)
        assertEquals(2, server.marks.map { it.watchedAt }.distinct().size)
    }

    @Test
    fun `an episode unmarked in between is a viewing of its own`() = test {
        mark(5)
        repository.unmarkEpisode(5)
        now = now.plusSeconds(20)
        mark(5)

        assertEquals(2, server.marks.map { it.clientRef }.distinct().size)
    }

    @Test
    fun `an episode taken back and marked again in a tunnel is watched once`() = test {
        mark(5)
        server.online = false
        repository.unmarkEpisode(5)
        now = now.plusSeconds(20)
        mark(5)
        assertEquals(2, repository.pending.value)

        // The mark alone would leave the server with two viewings (#567).
        server.online = true
        repository.sync()
        assertEquals(listOf("mark 5", "unmark 5", "mark 5"), server.calls)
        assertEquals(2, server.marks.map { it.clientRef }.distinct().size)
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `an episode taken back with others and marked again is a viewing of its own`() = test {
        mark(5)
        repository.takeBack(listOf(6, 5), undo = true)
        now = now.plusSeconds(20)
        mark(5)

        assertEquals(2, server.marks.map { it.clientRef }.distinct().size)
    }

    @Test
    fun `an undo says that it is one, sent at once and from the queue, and an unwatching does not`() = test {
        repository.takeBack(listOf(1), undo = true)
        repository.takeBack(listOf(2), undo = false)
        repository.unmarkEpisode(3)
        server.online = false
        repository.takeBack(listOf(4), undo = true)
        repository.takeBack(listOf(5), undo = false)
        server.online = true
        repository.sync()

        assertEquals(listOf("unmark 1", "unmark 2", "unmark 3", "unmark 4", "unmark 5"), server.calls)
        assertEquals(listOf(1L, 4L), server.undone)
    }

    @Test
    fun `what is taken back together waits together once the connection goes`() = test {
        server.held = CompletableDeferred()
        val together = async {
            repository.takeBack(listOf(3, 2, 1), undo = true, status = 7L to UpdateWatchlistItem.Status.ON_HOLD)
        }
        runCurrent()
        // The first gets through, the second does not.
        val first = server.held
        server.held = CompletableDeferred()
        first?.complete(Unit)
        runCurrent()
        server.dropsNext = true
        server.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(OfflineRepository.Together(4, Written.Queued), together.await())
        assertEquals(listOf("unmark 3"), server.calls)
        // Not the first again, and nothing sent past the one that was cut off.
        assertEquals(
            listOf(
                PendingMutation.UnmarkEpisode(1, 2, undo = true),
                PendingMutation.UnmarkEpisode(2, 1, undo = true),
                PendingMutation.UpdateLibraryItem(3, 7, "ON_HOLD"),
            ),
            queue.pending(),
        )
    }

    @Test
    fun `an episode marked afresh has a reference and a time of its own`() = test {
        mark(5)
        now = now.plus(Duration.ofDays(30))
        mark(5)

        // Nothing waited the second time: that is a rewatch, and stays one.
        assertEquals(2, server.marks.map { it.clientRef }.distinct().size)
        assertEquals(2, server.marks.map { it.watchedAt }.distinct().size)
    }

    // MARK: - What Up Next offers

    @Test
    fun `Up Next leaves out an episode whose mark waits`() = test {
        server.upNext = listOf(next(titleId = 1, episodeId = 11), next(titleId = 2, episodeId = 21))
        assertEquals(listOf(11L, 21L), upNextIds())

        // In the tunnel the last list is all there is, and it still names
        // the episode just marked. Tapped again, it became a rewatch.
        server.online = false
        mark(11)
        assertEquals(listOf(21L), upNextIds())

        // Signal for reading, and the server failing on the mark: its fresh
        // list names the episode as well, for the same reason.
        server.online = true
        server.answer = { 500 }
        repository.sync()
        assertEquals(listOf(21L), upNextIds())

        // Sent: the server says what comes next.
        server.answer = { 200 }
        repository.sync()
        server.upNext = listOf(next(titleId = 1, episodeId = 12), next(titleId = 2, episodeId = 21))
        assertEquals(listOf(12L, 21L), upNextIds())
    }

    @Test
    fun `a waiting catch-up hides its series, whichever episode the card offers`() = test {
        // "Mark up to here" on episode 5 while Home offers episode 1: the
        // card stayed, was tapped, and the single mark arrived after the
        // catch-up as a rewatch.
        server.upNext = listOf(next(titleId = 1, episodeId = 11), next(titleId = 2, episodeId = 21))
        upNextIds()

        server.online = false
        repository.markWatchedUpTo(episodeId = 15, titleId = 1)

        assertEquals(listOf(21L), upNextIds())
    }

    @Test
    fun `a waiting season mark hides its series too`() = test {
        server.upNext = listOf(next(titleId = 1, episodeId = 11), next(titleId = 2, episodeId = 21))
        upNextIds()

        server.online = false
        repository.markSeasonWatched(titleId = 1, seasonNumber = 1)

        assertEquals(listOf(21L), upNextIds())
    }

    @Test
    fun `a catch-up and a season keep the time they were marked, however late they are sent`() = test {
        val friday = now.atOffset(ZoneOffset.UTC)
        server.online = false
        repository.markWatchedUpTo(episodeId = 15, titleId = 1)
        repository.markSeasonWatched(titleId = 2, seasonNumber = 1)

        now = now.plus(Duration.ofDays(3))
        server.online = true
        repository.sync()
        repository.markSeasonWatched(titleId = 3, seasonNumber = 1)

        assertEquals(listOf("up to 15", "season 2/1", "season 3/1"), server.calls)
        assertEquals(listOf(friday, friday, friday.plusDays(3)), server.rangeTimes)
    }

    @Test
    fun `Up Next leaves out a series that was put on hold or dropped, waiting or not`() = test {
        val cards = listOf(
            next(titleId = 1, episodeId = 11).copy(libraryItemId = 101),
            next(titleId = 2, episodeId = 21).copy(libraryItemId = 102),
            next(titleId = 3, episodeId = 31),
        )
        server.upNext = cards
        upNextIds()

        server.online = false
        repository.updateLibraryItem(101, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.ON_HOLD))
        repository.updateLibraryItem(102, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.DROPPED))
        assertEquals(listOf(31L), upNextIds())

        // Taken back while it waits: the later change is the one that counts.
        repository.updateLibraryItem(102, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.WATCHING))
        assertEquals(listOf(21L, 31L), upNextIds())

        // Sent, and offline again: the kept list knows.
        server.online = true
        repository.sync()
        server.online = false
        assertEquals(listOf(21L, 31L), upNextIds())
    }

    @Test
    fun `a list that was on its way when a mark was accepted does not offer its episode`() = test {
        // Asked for before the mark, answered after it: the server made the
        // list without the mark, and nothing waits in the queue to say so.
        server.upNext = listOf(next(titleId = 1, episodeId = 11), next(titleId = 2, episodeId = 21))
        server.listHeld = CompletableDeferred()
        val list = async { upNextIds() }
        runCurrent()

        assertEquals(Written.Sent, mark(11))
        server.listHeld?.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(21L), list.await())
        // Nor does the copy kept for a day without signal.
        server.online = false
        assertEquals(listOf(21L), upNextIds())
    }

    @Test
    fun `a list asked for after the mark is the server's word`() = test {
        server.upNext = listOf(next(titleId = 1, episodeId = 11))
        assertEquals(Written.Sent, mark(11))

        // The viewing was taken back with Undo, say, and the server offers
        // the episode again. It is right.
        assertEquals(listOf(11L), upNextIds())
    }

    @Test
    fun `the list kept for later forgets an episode once its mark was sent`() = test {
        // The mark goes through and the reload after it does not: the list
        // that is kept was made before the mark. Hours later, still without
        // signal, it must not offer the episode again.
        server.upNext = listOf(next(titleId = 1, episodeId = 11), next(titleId = 2, episodeId = 21))
        upNextIds()
        assertEquals(Written.Sent, mark(11))

        server.online = false
        now = now.plus(Duration.ofHours(5))

        assertEquals(listOf(21L), upNextIds())
    }

    @Test
    fun `the list kept for later forgets a series once its catch-up or its season was sent`() = test {
        server.upNext = listOf(next(titleId = 1, episodeId = 11), next(titleId = 2, episodeId = 21))
        upNextIds()
        assertEquals(Written.Sent, repository.markWatchedUpTo(episodeId = 15, titleId = 1))

        server.online = false
        assertEquals(listOf(21L), upNextIds())

        server.online = true
        assertEquals(Written.Sent, repository.markSeasonWatched(titleId = 2, seasonNumber = 1))

        server.online = false
        assertEquals(emptyList<Long>(), upNextIds())
    }

    @Test
    fun `a list that arrives after sign-out is not kept for the next person`() = test {
        server.upNext = listOf(next(titleId = 1, episodeId = 11))
        server.listHeld = CompletableDeferred()
        val list = async { upNextIds() }
        runCurrent()

        repository.clearLocalData()
        server.listHeld?.complete(Unit)
        advanceUntilIdle()

        // Handed back to the screen that asked, which is going away.
        assertEquals(listOf(11L), list.await())
        // Not what the next person finds without a connection.
        server.online = false
        assertTrue(repository.upNext() is ApiResult.Failure.Offline)
    }

    @Test
    fun `the list kept for later forgets a series once its catch-up went out from the queue`() = test {
        server.upNext = listOf(next(titleId = 1, episodeId = 11), next(titleId = 2, episodeId = 21))
        upNextIds()
        server.online = false
        repository.markWatchedUpTo(episodeId = 15, titleId = 1)

        server.online = true
        repository.sync()
        server.online = false
        now = now.plus(Duration.ofHours(5))

        assertEquals(listOf("up to 15"), server.calls)
        assertEquals(listOf(21L), upNextIds())
    }

    // MARK: - What the screens are told

    @Test
    fun `how many changes wait is known the moment it changes`() = test {
        assertEquals(0, repository.pending.value)

        server.online = false
        repository.unmarkEpisode(1)
        repository.unmarkEpisode(2)
        assertEquals(2, repository.pending.value)

        server.online = true
        repository.sync()
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `every run through the queue is reported, whoever started it`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        assertTrue(outcomes.isEmpty())

        // Started by the next change, not by the app coming to the front.
        server.online = true
        repository.unmarkEpisode(2)
        advanceUntilIdle()

        assertEquals(2, outcomes.single().sent)
    }

    @Test
    fun `a list that loads shows a connection, and what waits goes out`() = test {
        for (read in listOf<suspend (OfflineRepository) -> Unit>({ it.upNextNow() }, { it.library() })) {
            val repository = newRepository()
            server.calls.clear()
            queue.enqueue { PendingMutation.UnmarkEpisode(it, 1) }

            // No proof of anything.
            server.online = false
            read(repository)
            advanceUntilIdle()
            assertEquals(1, queue.pending().size)

            server.online = true
            read(repository)
            advanceUntilIdle()
            assertEquals(listOf("unmark 1"), server.calls)
            assertEquals(emptyList<PendingMutation>(), queue.pending())
        }
    }

    @Test
    fun `a list that loads is no reason to try again what the server fails on`() = test {
        val repository = newRepository()
        server.answer = { if (it == "unmark 1") 500 else 200 }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, 1) }
        repository.sync()
        val tried = server.calls.toList()

        repository.upNextNow()
        advanceUntilIdle()
        assertEquals(tried, server.calls)
    }

    @Test
    fun `changes that join the queue together are sent by one run`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        server.online = true

        repository.unmarkEpisode(2)
        repository.unmarkEpisode(3)
        repository.unmarkEpisode(4)
        advanceUntilIdle()

        assertEquals(listOf("unmark 1", "unmark 2", "unmark 3", "unmark 4"), server.calls)
        assertEquals(listOf(4), outcomes.map { it.sent })
    }

    @Test
    fun `a change that was thrown away is counted until the person has been told`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        repository.unmarkEpisode(2)

        server.online = true
        server.answer = { 422 }
        repository.sync()

        assertEquals(2, repository.lost.value)
        assertEquals(0, repository.pending.value)
        // Also by an app that was not running when it happened, or was
        // closed before the notice was read.
        assertEquals(2, newRepository().lost.value)

        repository.lostShown()
        assertEquals(0, repository.lost.value)
        assertEquals(0, newRepository().lost.value)
    }

    // MARK: - Signing out

    @Test
    fun `what a run gave up before sign-out is not counted for the next person`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        repository.unmarkEpisode(2)
        // The run the second one asked for finds no connection either.
        advanceUntilIdle()
        server.online = true
        // The first is refused at once; the second is with the server when
        // the person signs out.
        server.answer = { call ->
            if (call == "unmark 1") {
                server.held = CompletableDeferred()
                422
            } else {
                200
            }
        }
        val run = async { repository.sync() }
        runCurrent()

        repository.clearLocalData()
        server.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, run.await().lost)
        assertEquals(0, repository.lost.value)
        assertEquals(0, newRepository().lost.value)
    }

    // MARK: - Whose changes they are

    /** A session as the server issues it: a token whose `sub` is the account. */
    private fun session(account: String): Tokens {
        val claims = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"iss":"watch-guru","sub":"$account"}""".toByteArray())
        return Tokens("e30.$claims.c2ln", "refresh $account", Instant.MAX)
    }

    private val owner = DataOwner(files)

    private fun signIn(tokens: TokenStore, clear: suspend () -> Unit = repository::clearLocalData): SessionStart {
        val auth = SessionRepository(unused(), Dispatchers.Unconfined)
        val end = SessionEnd(tokens, FakePush(scope.backgroundScope).devices, auth, clear, scope.backgroundScope)
        return SessionStart(tokens, end, owner, clear, Dispatchers.Unconfined)
    }

    /** One mark waits and the library is kept, then the session ends by itself. */
    private suspend fun expiredWithAMarkWaiting(tokens: TokenStore) {
        server.upNext = listOf(next(titleId = 1, episodeId = 11))
        upNextIds()
        server.online = false
        mark(5)
        tokens.clear()
    }

    @Test
    fun `the same person back after a lost session has their marks sent`() = test {
        val tokens = InMemoryTokenStore()
        signIn(tokens).begin(session("anna"))
        expiredWithAMarkWaiting(tokens)

        signIn(tokens).begin(session("anna"))
        assertEquals(listOf(11L), upNextIds())
        server.online = true
        repository.sync()

        assertEquals(listOf("mark 5"), server.calls)
        assertEquals(session("anna"), tokens.tokens())
    }

    @Test
    fun `somebody else signing in after a lost session sends nothing and starts empty`() = test {
        val tokens = InMemoryTokenStore()
        signIn(tokens).begin(session("anna"))
        expiredWithAMarkWaiting(tokens)

        signIn(tokens) {
            // Before there is a session to send anything with.
            assertNull(tokens.tokens())
            repository.clearLocalData()
        }.begin(session("ben"))

        assertTrue(repository.upNext() is ApiResult.Failure.Offline)
        server.online = true
        repository.sync()
        assertEquals(emptyList<String>(), server.calls)

        // From here on it is theirs.
        expiredWithAMarkWaiting(tokens)
        signIn(tokens).begin(session("ben"))
        assertEquals(1, queue.pending().size)
    }

    @Test
    fun `a session from before the account was written down keeps its marks`() = test {
        val tokens = InMemoryTokenStore(session("anna"))
        signIn(tokens).resume()
        expiredWithAMarkWaiting(tokens)

        signIn(tokens).begin(session("anna"))

        assertEquals(1, queue.pending().size)
    }

    @Test
    fun `marks of nobody known go to nobody`() = test {
        val tokens = InMemoryTokenStore()
        expiredWithAMarkWaiting(tokens)

        // Neither for an account the token names, nor for one it does not.
        signIn(tokens).begin(session("anna"))
        assertTrue(queue.pending().isEmpty())
        mark(6)
        signIn(tokens).begin(Tokens("unreadable", "refresh", Instant.MAX))
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a name that cannot be deleted does not stay on somebody else's marks`() = test {
        val stuck = InMemoryFileStore()
        val owner = DataOwner(object : FileStore by stuck {
            override fun delete(name: String) = Unit
        })
        owner.handOver("anna") {}
        owner.handOver("ben") {}

        var cleared = false
        owner.handOver("anna") { cleared = true }
        assertTrue(cleared)
    }

    @Test
    fun `clearing that was cut off is done again at the next sign-in`() = test {
        val tokens = InMemoryTokenStore()
        signIn(tokens).begin(session("anna"))
        expiredWithAMarkWaiting(tokens)

        runCatching { signIn(tokens) { throw IOException("closed") }.begin(session("ben")) }
        assertNull(tokens.tokens())
        // Even for the first person: what is left may be half of it.
        signIn(tokens).begin(session("anna"))

        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `signing out leaves no count behind`() = test {
        server.online = false
        repository.unmarkEpisode(1)

        repository.clearLocalData()

        assertEquals(0, repository.pending.value)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a change still waiting for its answer at sign-out is not kept for the next user`() = test {
        server.stalled = true
        val written = async { repository.unmarkEpisode(1) }
        runCurrent()

        repository.clearLocalData()
        advanceUntilIdle()

        // It gave up waiting after the queue was cleared. Kept then, it
        // would have been sent under whoever signs in next.
        assertTrue(written.await() is Written.Failed)
        assertTrue(queue.pending().isEmpty())
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `a change waiting for its turn at sign-out is not sent for the next user`() = test {
        server.held = CompletableDeferred()
        val first = async { repository.unmarkEpisode(1) }
        runCurrent()
        val second = async { repository.unmarkEpisode(2) }
        runCurrent()

        repository.clearLocalData()
        server.held?.complete(Unit)
        advanceUntilIdle()

        assertTrue(second.await() is Written.Failed)
        assertEquals(listOf("unmark 1"), server.calls)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `what is taken back together stops at sign-out`() = test {
        server.held = CompletableDeferred()
        val together = async { repository.takeBack(listOf(3, 2, 1), undo = false) }
        runCurrent()

        repository.clearLocalData()
        server.held?.complete(Unit)
        advanceUntilIdle()

        // The rest would go out under whoever signs in next.
        val (done, written) = together.await()
        assertEquals(1, done)
        assertTrue(written is Written.Failed)
        assertEquals(listOf("unmark 3"), server.calls)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a run through the queue sends nothing more once the user has signed out`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        repository.unmarkEpisode(2)
        server.online = true
        server.held = CompletableDeferred()
        val run = async { repository.sync() }
        runCurrent()

        // The first change is with the server. The second was read from the
        // queue before it was cleared, and would go out under the next
        // user's name.
        repository.clearLocalData()
        server.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("unmark 1"), server.calls)
        assertEquals(0, run.await().sent)
    }

    @Test
    fun `an answer that comes back after sign-out removes nothing of the next user's`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        server.online = true
        server.held = CompletableDeferred()
        val run = async { repository.sync() }
        runCurrent()

        repository.clearLocalData()
        // The next user's first change gets the first number again.
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 7) }
        server.held?.complete(Unit)
        advanceUntilIdle()

        run.await()
        assertEquals(listOf(7L), queue.pending().map { (it as PendingMutation.UnmarkEpisode).episodeId })
    }

    // MARK: - A connection that stalls

    @Test
    fun `a change with no answer is kept instead of leaving the screen waiting`() = test {
        server.stalled = true

        val written = repository.unmarkEpisode(1)

        assertEquals(Written.Queued, written)
        assertEquals(WRITE_PATIENCE_MS, testScheduler.currentTime)
        assertEquals(1, repository.pending.value)
    }

    @Test
    fun `a queue that gets no answer does not hold a new change at all`() = test {
        server.online = false
        repository.unmarkEpisode(1)
        server.online = true
        server.stalled = true

        val written = repository.unmarkEpisode(2)

        // Kept at once, before anything is asked of the network: on disk,
        // and the screen is not left waiting behind a connection that does
        // not answer.
        assertEquals(Written.Queued, written)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })

        // The run it asked for tries the head of the queue once, and stops.
        advanceUntilIdle()
        assertEquals(WRITE_PATIENCE_MS, testScheduler.currentTime)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })
    }

    @Test
    fun `a change outlives the screen it was made on`() = test {
        // Marked, and straight back to the list: the screen's own work is
        // cancelled while the change still waits for an answer. It must end
        // up sent or kept, never neither.
        server.stalled = true
        val screen = launch { repository.unmarkEpisode(1) }
        runCurrent()

        screen.cancel()
        advanceUntilIdle()

        assertEquals(listOf(1L), queue.pending().map { it.id })
        assertEquals(1, repository.pending.value)
    }

    // MARK: - The Library while something waits (#413)

    private suspend fun library(status: WatchlistControllerApi.StatusListWatchlist? = null) =
        (repository.library(status) as ApiResult.Success).value

    @Test
    fun `a title removed offline stays away, and a status set offline stays set`() = test {
        server.library = listOf(item(1), item(2), item(3))
        library()
        server.online = false
        repository.removeFromLibrary(1, UsageEvent.MediaType.TV, wasOnWatchlist = false)
        repository.updateLibraryItem(
            2,
            UpdateWatchlistItem(status = UpdateWatchlistItem.Status.DROPPED, rating = 8.toBigDecimal()),
        )

        // From the last list kept, and from the server before it has them.
        for (online in listOf(false, true)) {
            server.online = online
            val shown = library()
            assertEquals(listOf(2L, 3L), shown.map { it.id })
            assertEquals(WatchlistItemResponse.Status.DROPPED, shown.first().status)
            assertEquals(8, shown.first().userRating?.toInt())
            assertEquals(item(3).status, shown.last().status)
        }
        assertEquals(2, repository.pending.value)
    }

    @Test
    fun `under a filter, a title whose waiting status does not match is left out`() = test {
        server.library = listOf(item(1), item(2))
        val filter = WatchlistControllerApi.StatusListWatchlist.valueOf(item(1).status.name)
        server.online = false
        repository.updateLibraryItem(1, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.DROPPED))
        server.online = true
        assertEquals(listOf(2L), library(filter).map { it.id })
    }

    @Test
    fun `a removal sent while the list was on its way is not undone by it`() = test {
        server.library = listOf(item(1), item(2))
        server.online = false
        repository.removeFromLibrary(1, UsageEvent.MediaType.TV, wasOnWatchlist = false)
        server.online = true
        server.listHeld = CompletableDeferred()
        val list = async { library() }
        runCurrent()

        repository.sync()
        assertEquals(0, repository.pending.value)
        server.listHeld?.complete(Unit)

        assertEquals(listOf(2L), list.await().map { it.id })
    }

    // MARK: - The home screen widget (#417)

    @Test
    fun `the last list is there through any failure, less what a waiting mark has dealt with`() = test {
        assertEquals(null, repository.keptUpNext())
        server.upNext = listOf(next(1, 11), next(2, 21))
        repository.upNext()

        server.listFails = true
        assertTrue(repository.upNextNow() is ApiResult.Failure)
        // The app says so and offers Retry; the widget has nobody to press it.
        assertTrue(repository.upNext() is ApiResult.Failure)
        // Both ask for all there is (#512): they keep it in the same place.
        assertEquals(setOf<Int?>(50), server.upNextLimits.toSet())
        assertEquals(listOf(11L, 21L), repository.keptUpNext()?.map { it.nextEpisodeId })

        server.online = false
        mark(11)
        assertEquals(listOf(21L), repository.keptUpNext()?.map { it.nextEpisodeId })
    }

    @Test
    fun `an undo takes back that one viewing, and the next mark is a new one`() = test {
        var eventId: Long? = null
        repository.markEpisodeWatched(5, 1, UsageEvent.EpisodeSource.WIDGET) { eventId = it }
        assertTrue(repository.undoMark(eventId!!, 5) is ApiResult.Success)
        mark(5)
        assertEquals(listOf("mark 5", "delete 1", "mark 5"), server.calls)
        // An undo, so a sync may still bring the real viewing (#479).
        assertEquals(listOf(1L), server.undone)
        assertEquals(2, server.marks.map { it.clientRef }.distinct().size)
    }

    @Test
    fun `an undo that failed leaves the mark what it was`() = test {
        repository.markEpisodeWatched(5, 1, UsageEvent.EpisodeSource.WIDGET)
        server.online = false
        assertTrue(repository.undoMark(1, 5) is ApiResult.Failure.Offline)
        assertEquals(0, repository.pending.value)
        server.online = true
        // Still the same viewing, should the row be tapped again.
        mark(5)
        assertEquals(1, server.marks.map { it.clientRef }.distinct().size)
    }

    private suspend fun upNextIds(): List<Long> =
        (repository.upNext() as ApiResult.Success).value.map { it.nextEpisodeId }

    private fun next(titleId: Long, episodeId: Long) = UpNextResponse(
        airedEpisodes = 10,
        nextEpisodeCode = "S01E0${episodeId % 10}",
        nextEpisodeId = episodeId,
        primaryTitle = "Series $titleId",
        titleId = titleId,
        watchedEpisodes = 1,
    )
}

/** An API this test never calls: every method of it says so. */
private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { _, method, _ -> throw UnsupportedOperationException("${method.name} is not used in this test") } as T

private fun bulk() = BulkMarkResponse(
    airedEpisodes = 10,
    alreadyWatched = 0,
    newlyMarked = 3,
    titleId = 1,
    watchedEpisodes = 3,
)

private fun item(id: Long) = WatchlistItemResponse(
    addedAt = OffsetDateTime.parse("2026-01-01T12:00:00Z"),
    favorite = false,
    id = id,
    priority = 0,
    status = WatchlistItemResponse.Status.WATCHLIST,
    title = TitleResponse(
        availability = emptyList(),
        genres = emptyList(),
        id = id,
        primaryTitle = "Title $id",
        providerId = id,
        titleType = TitleResponse.TitleType.MOVIE,
    ),
)
