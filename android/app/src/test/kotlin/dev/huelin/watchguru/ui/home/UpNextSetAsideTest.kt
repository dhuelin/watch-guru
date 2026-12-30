package dev.huelin.watchguru.ui.home

import android.content.SharedPreferences
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.LogEpisodeWatched
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.WrapStore
import dev.huelin.watchguru.data.offline.InMemoryFileStore
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.di.NetworkModule
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.OffsetDateTime

/** Putting a series on hold, or dropping it, from its Up Next card (#461). */
@OptIn(ExperimentalCoroutinesApi::class)
class UpNextSetAsideTest {

    private val main = StandardTestDispatcher()
    private val files = InMemoryFileStore()
    private val json = NetworkModule.json()

    private var refuses = false
    private var online = true
    private val sent = mutableListOf<Pair<Long, UpdateWatchlistItem.Status?>>()

    /** The history entries deleted, and whether each was an undo. */
    private val deleted = mutableListOf<Pair<Long, Boolean?>>()

    /** Series whose last episode has been marked. */
    private val finished = mutableSetOf<Long>()

    /** The server's list: without what is on hold or dropped, or finished. */
    private fun listed(): List<UpNextResponse> {
        val last = sent.toMap()
        return (1L..3L).map(::card)
            .filter { last[it.libraryItemId] in listOf(null, UpdateWatchlistItem.Status.WATCHING) }
            .filterNot { it.titleId in finished }
    }

    private val history = object : WatchHistoryControllerApi by unused<WatchHistoryControllerApi>() {
        override suspend fun deleteWatchEvent(eventId: Long, undo: Boolean?): Response<Unit> {
            deleted += eventId to undo
            finished.clear()
            return Response.success(Unit)
        }

        override suspend fun getUpNext(limit: Int?): Response<List<UpNextResponse>> {
            if (!online) throw IOException("offline")
            val now = listed()
            delay(1_000)
            return Response.success(now)
        }

        override suspend fun logEpisodeWatched(logEpisodeWatched: LogEpisodeWatched): Response<WatchEventResponse> {
            delay(1_000)
            if (!online) throw IOException("offline")
            val title = logEpisodeWatched.episodeId / 10
            finished += title
            return Response.success(
                WatchEventResponse(
                    id = 1, primaryTitle = "Series $title", rewatch = false, titleId = title,
                    watchedAt = OffsetDateTime.parse("2026-12-01T12:00:00Z"),
                ),
            )
        }
    }

    private val watchlist = object : WatchlistControllerApi by unused<WatchlistControllerApi>() {
        override suspend fun updateWatchlistItem(
            itemId: Long,
            updateWatchlistItem: UpdateWatchlistItem,
        ): Response<WatchlistItemResponse> {
            if (!online) throw IOException("offline")
            delay(1_000)
            if (refuses) return Response.error(422, "{}".toResponseBody("application/json".toMediaType()))
            sent += itemId to updateWatchlistItem.status
            return Response.success(entry(itemId))
        }
    }

    private val network = WatchGuruRepository(
        titles = unused(), watchlist = watchlist, history = history, me = unused(), servers = unused(),
        streaming = unused(), trakt = unused(), plex = unused(), imports = unused(), notifications = unused(),
        io = main,
    )

    private val repository = OfflineRepository(
        network = network,
        cache = SnapshotCache(files, json),
        queue = MutationQueue(files, json),
        io = main,
        background = CoroutineScope(main),
    )

    private fun TestScope.home() =
        HomeViewModel(repository, network, WrapStore(unused<SharedPreferences>()), ProfileEvents())
            .also { advanceUntilIdle() }

    private val HomeViewModel.shown get() = upNext.value.contentOrNull().orEmpty().map { it.titleId }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `the card goes with the tap and stays away from a list made before it`() = runTest(main) {
        val home = home()
        home.refresh()
        runCurrent()
        home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
        assertEquals(listOf(1L, 3L), home.shown)

        advanceUntilIdle()
        assertEquals(listOf(1L, 3L), home.shown)
        assertEquals(listOf(102L to UpdateWatchlistItem.Status.DROPPED), sent)
        assertEquals(2L, home.setAside.value?.entry?.titleId)
    }

    @Test
    fun `Undo puts the card back in its place, as Watching`() = runTest(main) {
        val home = home()
        home.setAside(card(2), UpdateWatchlistItem.Status.ON_HOLD)
        advanceUntilIdle()

        home.undoSetAside()
        assertEquals(listOf(1L, 2L, 3L), home.shown)
        advanceUntilIdle()

        assertEquals(listOf(1L, 2L, 3L), home.shown)
        assertEquals(102L to UpdateWatchlistItem.Status.WATCHING, sent.last())
        assertNull(home.setAside.value)
    }

    @Test
    fun `Undo leaves a status chosen since alone`() = runTest(main) {
        val home = home()
        home.setAside(card(2), UpdateWatchlistItem.Status.ON_HOLD)
        advanceUntilIdle()
        repository.updateLibraryItem(102, UpdateWatchlistItem(status = UpdateWatchlistItem.Status.DROPPED))

        home.undoSetAside()
        advanceUntilIdle()

        assertEquals(102L to UpdateWatchlistItem.Status.DROPPED, sent.last())
    }

    @Test
    fun `a refusal brings the card back and Retry sends it again`() = runTest(main) {
        val home = home()
        refuses = true
        home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 3L), home.shown)
        assertNull(home.setAside.value)

        refuses = false
        assertNotNull(home.refused.value)
        home.refused.value?.retry?.invoke()
        advanceUntilIdle()
        assertEquals(listOf(1L, 3L), home.shown)
    }

    @Test
    fun `Undo while the list is read again keeps the card, whatever that list says`() = runTest(main) {
        val home = home()
        home.setAside(card(2), UpdateWatchlistItem.Status.ON_HOLD)
        advanceTimeBy(1_500)
        home.undoSetAside()

        repeat(20) {
            assertEquals(listOf(1L, 2L, 3L), home.shown)
            advanceTimeBy(250)
        }
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 3L), home.shown)
    }

    @Test
    fun `Undo without a connection keeps the card until it was sent, and then believes the server`() = runTest(main) {
        val home = home()
        home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()

        online = false
        home.undoSetAside()
        advanceUntilIdle()
        home.refresh()
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 3L), home.shown)
        assertNull(home.failure.value)

        online = true
        repository.sync()
        sent += 102L to UpdateWatchlistItem.Status.ON_HOLD // on another phone
        home.refresh()
        advanceUntilIdle()
        assertEquals(listOf(1L, 3L), home.shown)
    }

    @Test
    fun `a waiting Undo does not bring back an episode marked since`() = runTest(main) {
        val home = home()
        online = false
        home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()
        home.undoSetAside()
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 3L), home.shown)

        repository.markWatchedUpTo(20, 2) // on the series' own screen
        home.refresh()
        advanceUntilIdle()
        assertEquals(listOf(1L, 3L), home.shown)
    }

    @Test
    fun `Undo does not offer an episode whose mark was on its way`() = runTest(main) {
        for (connected in listOf(true, false)) {
            online = true
            finished.clear()
            val home = home()
            online = connected
            home.markWatched(card(2))
            runCurrent()
            home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
            advanceUntilIdle()
            home.undoSetAside()
            advanceUntilIdle()
            assertEquals(listOf(1L, 3L), home.shown)
            home.refresh()
            advanceUntilIdle()
            assertEquals(listOf(1L, 3L), home.shown)
        }
    }

    @Test
    fun `a second Undo is not ended by the first one having been sent`() = runTest(main) {
        val home = home()
        online = false
        home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()
        home.undoSetAside()
        advanceUntilIdle()
        home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
        advanceUntilIdle()

        online = true
        repository.sync()
        home.refresh()
        runCurrent()
        home.undoSetAside()
        repeat(20) {
            assertEquals(listOf(1L, 2L, 3L), home.shown)
            advanceTimeBy(250)
        }
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 3L), home.shown)
    }

    @Test
    fun `the last card leaves an empty Up Next, and two in a row stay away`() = runTest(main) {
        val home = home()
        home.setAside(card(1), UpdateWatchlistItem.Status.DROPPED)
        home.setAside(card(2), UpdateWatchlistItem.Status.DROPPED)
        repeat(20) {
            assertEquals(listOf(3L), home.shown)
            advanceTimeBy(250)
        }
        home.setAside(card(3), UpdateWatchlistItem.Status.DROPPED)
        assertEquals(UiState.Empty, home.upNext.value)
        advanceUntilIdle()
        assertEquals(UiState.Empty, home.upNext.value)
    }

    @Test
    fun `Undo of a mark says that it is one and brings the card back`() = runTest(main) {
        val home = home()
        home.markWatched(card(2))
        advanceUntilIdle()
        assertEquals(listOf(1L, 3L), home.shown)

        home.undoLastMark()
        advanceUntilIdle()
        assertEquals(listOf<Pair<Long, Boolean?>>(1L to true), deleted)
        assertEquals(listOf(1L, 2L, 3L), home.shown)
    }

    private fun card(title: Long) = UpNextResponse(
        airedEpisodes = 10, nextEpisodeCode = "S01E02", nextEpisodeId = title * 10,
        primaryTitle = "Series $title", titleId = title, watchedEpisodes = 1, libraryItemId = 100 + title,
    )

    private fun entry(id: Long) = WatchlistItemResponse(
        addedAt = OffsetDateTime.parse("2026-12-01T12:00:00Z"),
        favorite = false,
        id = id,
        priority = 0,
        status = WatchlistItemResponse.Status.DROPPED,
        title = TitleResponse(
            availability = emptyList(), genres = emptyList(), id = id, primaryTitle = "Series $id",
            providerId = id, titleType = TitleResponse.TitleType.TV_SERIES,
        ),
    )
}

/** An API the tests never ask. */
@Suppress("UNCHECKED_CAST")
private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { _, method, _ -> throw IOException("${method.name} is not asked here") } as T
