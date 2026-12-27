package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.OfflineRepository.Written
import dev.huelin.watchguru.data.offline.InMemoryFileStore
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.PendingMutation
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.data.offline.SyncEngine
import dev.huelin.watchguru.di.NetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Changes made without a signal, seen from the screens' side (#412).
 *
 * [dev.huelin.watchguru.data.offline.OfflineSyncTest] pins what the queue and
 * the engine do with one change. These pin what holds between changes: that
 * they reach the server in the order they were made, whichever of them had to
 * wait, and that a mark which waits is neither offered again nor sent as a
 * second viewing.
 */
class OfflineRepositoryTest {

    /** A server the test steers: what it answers, and what reached it, in order. */
    private class Server {
        var online = true

        /** Never answers at all: a connection that stalls. */
        var stalled = false

        /** The status for a call, by what it is. */
        var answer: (call: String) -> Int = { 200 }

        /** Every change that reached the server, as it would say it. */
        val calls = mutableListOf<String>()
        val marks = mutableListOf<LogEpisodeWatched>()
        var upNext = emptyList<UpNextResponse>()

        suspend fun <T> respond(call: String, body: () -> T): Response<T> {
            if (stalled) awaitCancellation()
            if (!online) throw IOException("no route to host")
            calls += call
            val status = answer(call)
            return if (status in 200..299) {
                Response.success(body())
            } else {
                Response.error(status, "".toResponseBody("application/json".toMediaType()))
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

        override suspend fun unmarkEpisode(episodeId: Long): Response<Unit> =
            server.respond("unmark $episodeId") { }

        override suspend fun getUpNext(limit: Int?): Response<List<UpNextResponse>> {
            // A read: not one of the changes whose order is under test.
            if (!server.online) throw IOException("no route to host")
            return Response.success(server.upNext)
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
    }

    private val json = NetworkModule.json()
    private var now = Instant.parse("2026-01-01T12:00:00Z")
    private val server = Server()
    private val files = InMemoryFileStore()
    private val queue = MutationQueue(files, json)
    private val outcomes = mutableListOf<SyncEngine.Outcome>()

    private val repository = OfflineRepository(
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
    )

    private suspend fun mark(episodeId: Long) =
        repository.markEpisodeWatched(episodeId, titleId = 9, source = UsageEvent.EpisodeSource.UP_NEXT)

    // MARK: - In the order they were made

    @Test
    fun `what waits is sent before a new change`() = runTest {
        // The status set once the signal is back used to go out at once, and
        // the older one from the tunnel after it, on the next return to the
        // app: the server ended on the older one.
        server.online = false
        assertEquals(Written.Queued, repository.unmarkEpisode(1))
        assertEquals(Written.Queued, repository.unmarkEpisode(2))

        server.online = true
        assertEquals(Written.Sent, repository.unmarkEpisode(3))

        assertEquals(listOf("unmark 1", "unmark 2", "unmark 3"), server.calls)
        assertEquals(0, repository.pending.value)
    }

    @Test
    fun `a new change waits behind what cannot be sent yet`() = runTest {
        server.online = false
        repository.unmarkEpisode(1)

        // The signal is back, and the server fails on the change that waits.
        server.online = true
        server.answer = { call -> if (call == "unmark 1") 500 else 200 }
        val written = repository.unmarkEpisode(2)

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
    fun `a change that is refused with nothing waiting is told to the screen, not queued`() = runTest {
        server.answer = { 422 }

        val written = repository.unmarkEpisode(1)

        assertTrue(written is Written.Failed)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a rating made in the tunnel and the status after it arrive as one change`() = runTest {
        server.online = false
        repository.updateLibraryItem(7, UpdateWatchlistItem(rating = 8.toBigDecimal()))
        repository.updateLibraryItem(7, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.COMPLETED))

        server.online = true
        repository.sync()

        assertEquals(listOf("update 7 COMPLETED rated 8"), server.calls)
    }

    // MARK: - A mark that waits

    @Test
    fun `an episode marked again while its mark waits is one viewing`() = runTest {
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
    fun `an episode marked again as its waiting mark goes out is still one viewing`() = runTest {
        server.online = false
        mark(5)

        // Back online, and tapped again before anything was sent: the mark
        // that waited goes first, and the tap repeats it under the same
        // reference and time, which the server files once.
        server.online = true
        now = now.plus(Duration.ofMinutes(40))
        assertEquals(Written.Sent, mark(5))

        assertEquals(2, server.marks.size)
        assertEquals(1, server.marks.map { it.clientRef }.distinct().size)
        assertEquals(1, server.marks.map { it.watchedAt }.distinct().size)
    }

    @Test
    fun `an episode marked afresh has a reference and a time of its own`() = runTest {
        mark(5)
        now = now.plus(Duration.ofDays(30))
        mark(5)

        // Nothing waited the second time: that is a rewatch, and stays one.
        assertEquals(2, server.marks.map { it.clientRef }.distinct().size)
        assertEquals(2, server.marks.map { it.watchedAt }.distinct().size)
    }

    @Test
    fun `Up Next leaves out an episode whose mark waits`() = runTest {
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
    fun `a waiting catch-up hides its episode from Up Next too`() = runTest {
        server.upNext = listOf(next(titleId = 1, episodeId = 11))
        upNextIds()

        server.online = false
        repository.markWatchedUpTo(11)

        assertEquals(emptyList<Long>(), upNextIds())
    }

    // MARK: - What the screens are told

    @Test
    fun `how many changes wait is known the moment it changes`() = runTest {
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
    fun `every run through the queue is reported, whoever started it`() = runTest {
        server.online = false
        repository.unmarkEpisode(1)
        assertTrue(outcomes.isEmpty())

        // Started by the next change, not by the app coming to the front.
        server.online = true
        repository.unmarkEpisode(2)

        assertEquals(1, outcomes.single().sent)
    }

    @Test
    fun `a change that was thrown away is counted until the person has been told`() = runTest {
        server.online = false
        repository.unmarkEpisode(1)
        repository.unmarkEpisode(2)

        server.online = true
        server.answer = { 422 }
        repository.sync()

        assertEquals(2, repository.lost.value)
        assertEquals(0, repository.pending.value)

        repository.lostShown()
        assertEquals(0, repository.lost.value)
    }

    @Test
    fun `signing out leaves no count behind`() = runTest {
        server.online = false
        repository.unmarkEpisode(1)

        repository.clearLocalData()

        assertEquals(0, repository.pending.value)
        assertTrue(queue.pending().isEmpty())
    }

    // MARK: - A connection that stalls

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a change with no answer is kept instead of leaving the screen waiting`() = runTest {
        server.stalled = true

        val written = repository.unmarkEpisode(1)

        assertEquals(Written.Queued, written)
        assertEquals(WRITE_PATIENCE_MS, testScheduler.currentTime)
        assertEquals(1, repository.pending.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a queue that gets no answer does not hold a new change for long`() = runTest {
        server.online = false
        repository.unmarkEpisode(1)
        server.online = true
        server.stalled = true

        val written = repository.unmarkEpisode(2)

        // One wait, for the change at the head of the queue; the new one is
        // not tried on a connection that has just shown it does not answer.
        assertEquals(Written.Queued, written)
        assertEquals(WRITE_PATIENCE_MS, testScheduler.currentTime)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a change outlives the screen it was made on`() = runTest {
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
