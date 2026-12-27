package dev.huelin.watchguru.data.offline

import dev.huelin.watchguru.data.ApiResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Working without a signal, and catching up afterwards.
 *
 * The ordering rules are what these mostly pin down. An unmark that overtakes
 * the mark it was meant to undo leaves an episode watched that the user
 * unwatched, and it does so silently, days later, on a device nobody is looking
 * at. That class of bug does not show up in manual testing.
 */
class OfflineSyncTest {

    private val json = Json { ignoreUnknownKeys = true }
    private var now = Instant.parse("2026-01-01T12:00:00Z")

    private fun queue(files: FileStore = InMemoryFileStore()) = MutationQueue(files, json)

    // MARK: - Queue

    @Test
    fun `mutations replay in the order they were made`() {
        val queue = queue()
        queue.enqueue { PendingMutation.MarkEpisodeWatched(it, episodeId = 1, titleId = 9, watchedAtEpochSecond = 0) }
        queue.enqueue { PendingMutation.MarkWatchedUpTo(it, episodeId = 5) }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 7) }

        assertEquals(listOf(1L, 2L, 3L), queue.pending().map { it.id })
    }

    @Test
    fun `a later change to the same target replaces the earlier one`() {
        // Toggling one episode forty times on a train must leave one entry, not
        // forty. Safe only because these operations are absolute rather than
        // relative -- "unmark episode 5" does not depend on what preceded it.
        val queue = queue()
        queue.enqueue { PendingMutation.MarkEpisodeWatched(it, episodeId = 5, titleId = 9, watchedAtEpochSecond = 0) }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 5) }
        queue.enqueue { PendingMutation.MarkEpisodeWatched(it, episodeId = 5, titleId = 9, watchedAtEpochSecond = 10) }

        val pending = queue.pending()
        assertEquals(1, pending.size)
        assertTrue(pending.single() is PendingMutation.MarkEpisodeWatched)
    }

    @Test
    fun `a bulk mark is not collapsed against a single episode`() {
        // "Mark all up to episode 5" covers a range; treating it as the same
        // target as episode 5 alone would silently drop the rest of the range.
        val queue = queue()
        queue.enqueue { PendingMutation.MarkEpisodeWatched(it, episodeId = 5, titleId = 9, watchedAtEpochSecond = 0) }
        queue.enqueue { PendingMutation.MarkWatchedUpTo(it, episodeId = 5) }

        assertEquals(2, queue.pending().size)
    }

    @Test
    fun `the queue survives a restart`() {
        // The case this whole layer exists for: three episodes marked on a
        // train, then the app is closed.
        val files = InMemoryFileStore()
        queue(files).enqueue {
            PendingMutation.MarkEpisodeWatched(it, episodeId = 1, titleId = 9, watchedAtEpochSecond = 1_700_000_000)
        }

        val afterRestart = queue(files).pending()

        assertEquals(1, afterRestart.size)
        val mark = afterRestart.single() as PendingMutation.MarkEpisodeWatched
        // The timestamp travels: replaying with "now" would file it as watched
        // when the train reached signal.
        assertEquals(1_700_000_000L, mark.watchedAtEpochSecond)
    }

    @Test
    fun `an unreadable queue is discarded rather than wedging every future sync`() {
        val files = InMemoryFileStore()
        files.write("pending-mutations.json", "{ this is not the queue you are looking for")

        assertTrue(queue(files).pending().isEmpty())
    }

    @Test
    fun `a rating that waits is carried into the status change that replaces it`() {
        // A change to a library entry says only what it changes. Rated in the
        // tunnel, then moved to Watched: replacing one with the other used to
        // lose the rating without a word (#412).
        val queue = queue()
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, rating = 8.0) }
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, status = "COMPLETED") }

        val update = queue.pending().single() as PendingMutation.UpdateLibraryItem
        assertEquals("COMPLETED", update.status)
        assertEquals(8.0, update.rating!!, 0.0)
    }

    @Test
    fun `a status that waits is carried into the rating that replaces it`() {
        val queue = queue()
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, status = "COMPLETED") }
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, clearRating = true) }

        val update = queue.pending().single() as PendingMutation.UpdateLibraryItem
        assertEquals("COMPLETED", update.status)
        assertEquals(true, update.clearRating)
        assertNull(update.rating)
    }

    @Test
    fun `the later of two ratings is the rating`() {
        // A rating and taking it back are one answer to one question, so the
        // later one wins whole: a cleared rating does not come back as the
        // score it cleared, and a new score does not stay cleared.
        val queue = queue()
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, rating = 8.0) }
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, clearRating = true) }
        val cleared = queue.pending().single() as PendingMutation.UpdateLibraryItem
        assertNull(cleared.rating)
        assertEquals(true, cleared.clearRating)

        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, rating = 6.0) }
        val rated = queue.pending().single() as PendingMutation.UpdateLibraryItem
        assertEquals(6.0, rated.rating!!, 0.0)
        assertTrue(rated.clearRating != true)
    }

    @Test
    fun `a change to another entry carries nothing over`() {
        val queue = queue()
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, rating = 8.0) }
        queue.enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 8, status = "COMPLETED") }

        val other = queue.pending().last() as PendingMutation.UpdateLibraryItem
        assertEquals(2, queue.pending().size)
        assertNull(other.rating)
    }

    @Test
    fun `the same viewing asked for again keeps its place in the order`() {
        // A second tap on an episode whose mark waits is that same viewing
        // (#412). Moved to the back of the queue it would be sent after the
        // changes made after it.
        val queue = queue()
        queue.enqueue {
            PendingMutation.MarkEpisodeWatched(it, episodeId = 5, titleId = 9, watchedAtEpochSecond = 100, clientRef = "a")
        }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 7) }
        val again = queue.enqueue {
            PendingMutation.MarkEpisodeWatched(it, episodeId = 5, titleId = 9, watchedAtEpochSecond = 100, clientRef = "a")
        }

        assertEquals(1L, again.id)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })
    }

    @Test
    fun `the mark that waits for an episode can be asked for`() {
        val queue = queue()
        assertNull(queue.waitingMark(5))

        queue.enqueue {
            PendingMutation.MarkEpisodeWatched(it, episodeId = 5, titleId = 9, watchedAtEpochSecond = 100, clientRef = "a")
        }
        assertEquals("a", queue.waitingMark(5)?.clientRef)
        assertNull(queue.waitingMark(6))

        // Unmarked since: nothing of it waits to be sent as watched.
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 5) }
        assertNull(queue.waitingMark(5))
    }

    // MARK: - Sync

    private fun engine(queue: MutationQueue, responses: MutableList<ApiResult<*>>) =
        SyncEngine(queue, clock = { now }) { responses.removeAt(0) }

    private val serverError = ApiResult.Failure.Unexpected(status = 500, message = "boom")

    @Test
    fun `a successful drain empties the queue`() = runTest {
        val queue = queue()
        repeat(3) { i -> queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = i.toLong()) } }

        val outcome = engine(queue, mutableListOf(
            ApiResult.Success(Unit), ApiResult.Success(Unit), ApiResult.Success(Unit),
        )).sync()

        assertEquals(3, outcome.sent)
        assertTrue(outcome.finished)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `going offline mid-drain stops rather than skipping ahead`() = runTest {
        // Skipping the stuck one to make progress would apply the rest out of
        // order.
        val queue = queue()
        repeat(3) { i -> queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = i.toLong()) } }

        val outcome = engine(queue, mutableListOf(
            ApiResult.Success(Unit), ApiResult.Failure.Offline, ApiResult.Success(Unit),
        )).sync()

        assertEquals(1, outcome.sent)
        assertTrue(outcome.stoppedOffline)
        // Both the failed one and everything behind it are still waiting, in
        // their original order.
        assertEquals(listOf(2L, 3L), queue.pending().map { it.id })
    }

    @Test
    fun `a permanent rejection is dropped so it cannot block the queue`() = runTest {
        // An episode that no longer exists will not start existing on the tenth
        // attempt, and keeping it would stall every later change for ever.
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 2) }

        val outcome = engine(queue, mutableListOf(
            ApiResult.Failure.NotFound, ApiResult.Success(Unit),
        )).sync()

        assertEquals(1, outcome.sent)
        assertEquals(1, outcome.dropped)
        assertTrue(outcome.finished)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a server error keeps the change for later`() = runTest {
        // The user's work is not thrown away because the server had a bad
        // minute.
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }

        val outcome = engine(queue, mutableListOf(serverError)).sync()

        assertEquals(0, outcome.sent)
        assertEquals(0, outcome.dropped)
        assertTrue(outcome.stoppedTransient)
        assertEquals(1, queue.pending().size)
    }

    @Test
    fun `a 4xx that is not 404 is still permanent`() = runTest {
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }

        val outcome = engine(queue, mutableListOf(
            ApiResult.Failure.Unexpected(status = 422, message = "no"),
        )).sync()

        assertEquals(1, outcome.dropped)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `not now is not no`() = runTest {
        // 408, 425 and 429 are the server (or something in front of it) asking
        // for the same request again later. Dropping a mark on one of them
        // would lose it without a word.
        for (status in listOf(408, 425, 429)) {
            val queue = queue()
            queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
            queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 2) }

            val outcome = engine(queue, mutableListOf(
                ApiResult.Failure.Unexpected(status = status, message = null),
            )).sync()

            assertEquals("status $status", 0, outcome.dropped)
            assertTrue("status $status", outcome.stoppedTransient)
            // In order, too: the one behind it waits rather than overtaking.
            assertEquals("status $status", listOf(1L, 2L), queue.pending().map { it.id })
        }
    }

    @Test
    fun `a session that could not be renewed keeps the change for later`() = runTest {
        // What a call fails as when its session could not be renewed just now
        // (SessionRepository.refresh): never a status of the refresh's own
        // that would read as the server's answer to the mark.
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }

        val outcome = engine(queue, mutableListOf(
            ApiResult.Failure.Unexpected(status = null, message = "session renewal answered 429"),
        )).sync()

        assertEquals(0, outcome.dropped)
        assertTrue(outcome.stoppedTransient)
        assertEquals(1, queue.pending().size)
    }

    @Test
    fun `what was thrown away is told apart from what was only gone`() = runTest {
        // "Not found" for an unmark or a removal is the state the user asked
        // for. Any other refusal is something they did that will not happen,
        // and that they are owed a word about.
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 2) }

        val outcome = engine(queue, mutableListOf(
            ApiResult.Failure.NotFound,
            ApiResult.Failure.Unexpected(status = 422, message = "no"),
        )).sync()

        assertEquals(2, outcome.dropped)
        assertEquals(1, outcome.lost)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `an answer the app cannot read is still an answer`() = runTest {
        // The server did what was asked; only this build cannot decode the
        // reply. Kept, it would be sent again on every sync for ever, each
        // time to the same end.
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 2) }

        val outcome = engine(queue, mutableListOf(
            ApiResult.Failure.Unexpected(status = null, message = "unexpected token", unreadable = true),
            ApiResult.Success(Unit),
        )).sync()

        assertEquals(2, outcome.sent)
        assertEquals(0, outcome.lost)
        assertTrue(outcome.finished)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `a change queued while a run is sending goes out in the same run`() = runTest {
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        val sent = mutableListOf<Long>()

        val outcome = SyncEngine(queue, clock = { now }) { mutation ->
            sent += (mutation as PendingMutation.UnmarkEpisode).episodeId
            if (sent.size == 1) queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 2) }
            ApiResult.Success(Unit)
        }.sync()

        assertEquals(listOf(1L, 2L), sent)
        assertEquals(2, outcome.sent)
        assertTrue(queue.pending().isEmpty())
    }

    // MARK: - A change the server keeps failing on (#412)

    /** Runs the engine once, with one answer per change it will try. */
    private suspend fun run(queue: MutationQueue, vararg answers: ApiResult<*>): SyncEngine.Outcome {
        val left = answers.toMutableList()
        return engine(queue, left).sync().also { assertTrue("answers not asked for: $left", left.isEmpty()) }
    }

    /** Two changes, the first of which the server has failed on [tries] times over [hours]. */
    private suspend fun queueWithAFailing(tries: Int, hours: Long): MutationQueue {
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 2) }
        repeat(tries) { i ->
            // The second change is never tried: one answer is all that is asked.
            val outcome = run(queue, serverError)
            assertTrue(outcome.stoppedTransient)
            if (i == 0) now = now.plus(Duration.ofHours(hours))
        }
        return queue
    }

    @Test
    fun `a change the server fails on for a day stops holding up the rest`() = runTest {
        // One change the server cannot take used to block every change behind
        // it for good, with nobody the wiser. After a day and several tries
        // the ones behind it are tried, and when one gets through the server
        // evidently works: the failure belongs to that change, and it goes.
        val queue = queueWithAFailing(tries = SyncEngine.STUCK_AFTER_TRIES - 1, hours = 24)

        val outcome = run(queue, serverError, ApiResult.Success(Unit))

        assertEquals(1, outcome.sent)
        assertEquals(1, outcome.dropped)
        assertEquals(1, outcome.lost)
        assertTrue(outcome.finished)
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `while nothing gets through nothing is given up`() = runTest {
        // An outage of a day and more: every change fails, so none of them is
        // the problem, and none is thrown away.
        val queue = queueWithAFailing(tries = SyncEngine.STUCK_AFTER_TRIES - 1, hours = 24)

        val outcome = run(queue, serverError, serverError)

        assertEquals(0, outcome.dropped)
        assertEquals(0, outcome.lost)
        assertTrue(outcome.stoppedTransient)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })
    }

    @Test
    fun `several failures within the day are not enough`() = runTest {
        // A bad afternoon: many tries, all of them today.
        val queue = queueWithAFailing(tries = SyncEngine.STUCK_AFTER_TRIES + 3, hours = 23)

        val outcome = run(queue, serverError)

        assertTrue(outcome.stoppedTransient)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })
    }

    @Test
    fun `a day with too few tries is not enough`() = runTest {
        // The app opened once before the weekend and once after it.
        val queue = queueWithAFailing(tries = SyncEngine.STUCK_AFTER_TRIES - 2, hours = 72)

        val outcome = run(queue, serverError)

        assertTrue(outcome.stoppedTransient)
        assertEquals(listOf(1L, 2L), queue.pending().map { it.id })
    }

    @Test
    fun `an answer that could not be read is no proof that the server works`() = runTest {
        // The one other way to that answer is a request this build could not
        // write, which says nothing about the server. So the change that
        // keeps failing stays, for a real success to decide.
        val queue = queueWithAFailing(tries = SyncEngine.STUCK_AFTER_TRIES - 1, hours = 24)

        val outcome = run(
            queue,
            serverError,
            ApiResult.Failure.Unexpected(status = null, message = "unexpected token", unreadable = true),
        )

        assertEquals(1, outcome.sent)
        assertEquals(0, outcome.lost)
        assertEquals(listOf(1L), queue.pending().map { it.id })
    }

    @Test
    fun `a change that waits behind a refusal later in the run is still kept`() = runTest {
        // Passed over, and the next change is refused rather than accepted:
        // a refusal says the server is answering, but it is the acceptance
        // of a change that shows it can take one.
        val queue = queueWithAFailing(tries = SyncEngine.STUCK_AFTER_TRIES - 1, hours = 24)

        val outcome = run(queue, serverError, ApiResult.Failure.Unexpected(status = 422, message = "no"))

        assertEquals(1, outcome.lost)
        assertEquals(listOf(1L), queue.pending().map { it.id })
        assertTrue(outcome.stoppedTransient)
    }

    @Test
    fun `the count of failures does not outlive its change`() = runTest {
        // Ids start again at 1 once the queue has emptied. A new change must
        // not inherit the failures of the one that had its number.
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        run(queue, serverError)
        assertEquals(1, queue.attemptsOf(1)?.count)

        run(queue, ApiResult.Success(Unit))
        assertNull(queue.attemptsOf(1))

        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 2) }
        assertEquals(1L, queue.pending().single().id)
        assertNull(queue.attemptsOf(1))
    }

    @Test
    fun `the count of failures survives a restart and goes with the queue`() = runTest {
        val files = InMemoryFileStore()
        val queue = queue(files)
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        run(queue, serverError)
        run(queue, serverError)

        assertEquals(2, queue(files).attemptsOf(1)?.count)

        // Signing out leaves nothing behind, the counts included.
        queue(files).clear()
        assertNull(queue(files).attemptsOf(1))
    }

    @Test
    fun `no network is not a failure of the server`() = runTest {
        // Weeks in a drawer without signal must not count against a change.
        val queue = queue()
        queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = 1) }
        repeat(SyncEngine.STUCK_AFTER_TRIES + 1) {
            run(queue, ApiResult.Failure.Offline)
            run(queue, ApiResult.Failure.Unexpected(status = 429, message = null))
            run(queue, ApiResult.Failure.Unauthorised)
            now = now.plus(Duration.ofDays(1))
        }

        assertNull(queue.attemptsOf(1))
    }

    @Test
    fun `an expired session stops the drain instead of burning the queue`() = runTest {
        // Nothing queued can succeed until the user signs in again. Continuing
        // would collect 401s for every entry and achieve nothing.
        val queue = queue()
        repeat(3) { i -> queue.enqueue { PendingMutation.UnmarkEpisode(it, episodeId = i.toLong()) } }

        val outcome = engine(queue, mutableListOf(ApiResult.Failure.Unauthorised)).sync()

        assertTrue(outcome.stoppedUnauthorised)
        assertEquals(3, queue.pending().size)
    }

    // MARK: - Snapshot cache

    private fun cache(files: FileStore = InMemoryFileStore()) =
        SnapshotCache(files, json, clock = { now })

    @Test
    fun `a snapshot round-trips`() {
        val files = InMemoryFileStore()
        cache(files).put("k", ListSerializer(String.serializer()), listOf("a", "b"))

        assertEquals(listOf("a", "b"), cache(files).get("k", ListSerializer(String.serializer()))?.value)
    }

    @Test
    fun `a snapshot older than the caller allows is not returned`() {
        val files = InMemoryFileStore()
        cache(files).put("k", String.serializer(), "old")

        now = now.plus(Duration.ofHours(2))

        assertNull(cache(files).get("k", String.serializer(), maxAge = Duration.ofHours(1)))
        // With no limit it is still worth showing: a stale library beats an
        // empty screen on a train, and the UI says how old it is.
        assertEquals("old", cache(files).get("k", String.serializer())?.value)
    }

    @Test
    fun `an unreadable snapshot is deleted rather than reparsed on every launch`() {
        val files = InMemoryFileStore()
        files.write("k", "not json")

        assertNull(cache(files).get("k", String.serializer()))
        assertNull(files.read("k"))
    }

    @Test
    fun `age is reported so the UI can say how stale it is`() {
        val files = InMemoryFileStore()
        cache(files).put("k", String.serializer(), "v")
        now = now.plus(Duration.ofMinutes(90))

        assertEquals(Duration.ofMinutes(90), cache(files).get("k", String.serializer())?.age)
    }

    // MARK: - Viewings, which are not idempotent

    @Test
    fun `two viewings of one film are two entries`() {
        // The one place collapsing by title would be wrong: a film and its
        // rewatch are two things the user did, and the history is a record of
        // viewings rather than of films.
        val queue = queue()
        queue.enqueue {
            PendingMutation.LogFilmWatched(it, titleId = 9, watchedAtEpochSecond = 0, clientRef = "a")
        }
        queue.enqueue {
            PendingMutation.LogFilmWatched(it, titleId = 9, watchedAtEpochSecond = 100, clientRef = "b")
        }

        assertEquals(2, queue.pending().size)
    }

    @Test
    fun `a queued viewing keeps its reference across a restart`() {
        // The reference is the whole mechanism: it is what lets the server
        // recognise a replay of a send that did arrive. One minted afresh on
        // each attempt would be the same as having none, and the viewing would
        // land twice -- the second time as a rewatch.
        val files = InMemoryFileStore()
        queue(files).enqueue {
            PendingMutation.LogFilmWatched(it, titleId = 9, watchedAtEpochSecond = 1_700_000_000, clientRef = "ref-1")
        }

        val afterRestart = queue(files).pending().single() as PendingMutation.LogFilmWatched
        assertEquals("ref-1", afterRestart.clientRef)
        assertEquals(1_700_000_000L, afterRestart.watchedAtEpochSecond)
    }

    @Test
    fun `a mark queued by an older build still replays`() {
        // Upgrading the app must not strand what is already queued: an entry
        // written before references existed has no field for one, and it has to
        // replay exactly as it used to.
        //
        // The old shape is derived by removing the field rather than written
        // out by hand, so this stays a test about compatibility rather than
        // about how the serializer spells a discriminator.
        val files = InMemoryFileStore()
        val current = json.encodeToString(
            ListSerializer(PendingMutation.serializer()),
            listOf(
                PendingMutation.MarkEpisodeWatched(
                    id = 1, episodeId = 4, titleId = 9,
                    watchedAtEpochSecond = 1_700_000_000, clientRef = "dropped",
                )
            ),
        )
        files.write("pending-mutations.json", current.replace(""","clientRef":"dropped"""", ""))

        val pending = queue(files).pending()
        assertEquals(1, pending.size)
        val mark = pending.single() as PendingMutation.MarkEpisodeWatched
        assertNull(mark.clientRef)
        assertEquals(4L, mark.episodeId)
    }

    @Test
    fun `a cleared rating survives a restart`() {
        // Without the flag a rating cleared offline would replay as an empty
        // update, and the old score would come back on the next reload.
        val files = InMemoryFileStore()
        queue(files).enqueue { PendingMutation.UpdateLibraryItem(it, itemId = 7, clearRating = true) }

        val update = queue(files).pending().single() as PendingMutation.UpdateLibraryItem
        assertEquals(true, update.clearRating)
        assertNull(update.rating)
    }

    @Test
    fun `a library update queued before ratings could be cleared still replays`() {
        val files = InMemoryFileStore()
        val current = json.encodeToString(
            ListSerializer(PendingMutation.serializer()),
            listOf(PendingMutation.UpdateLibraryItem(id = 1, itemId = 7, rating = 8.0, clearRating = false)),
        )
        files.write("pending-mutations.json", current.replace(""","clearRating":false""", ""))

        val update = queue(files).pending().single() as PendingMutation.UpdateLibraryItem
        assertNull(update.clearRating)
        assertEquals(8.0, update.rating!!, 0.0)
    }
}
