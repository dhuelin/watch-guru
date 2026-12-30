package dev.huelin.watchguru.ui

import android.content.SharedPreferences
import dev.huelin.watchguru.api.apis.TraktControllerApi
import dev.huelin.watchguru.api.apis.WatchHistoryControllerApi
import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.SyncResultResponse
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.TraktStatusResponse
import dev.huelin.watchguru.api.models.UpNextResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.api.models.WatchlistSyncResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.LayoutStore
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.TraktCallbacks
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.WrapStore
import dev.huelin.watchguru.data.offline.InMemoryFileStore
import dev.huelin.watchguru.data.offline.MutationQueue
import dev.huelin.watchguru.data.offline.SnapshotCache
import dev.huelin.watchguru.di.NetworkModule
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.home.HomeViewModel
import dev.huelin.watchguru.ui.library.LibraryViewModel
import dev.huelin.watchguru.ui.trakt.TraktViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.OffsetDateTime

/** A connection that is slow rather than gone (#439): the list as last seen, and the answer when it comes. */
@OptIn(ExperimentalCoroutinesApi::class)
class SlowConnectionTest {

    private val main = StandardTestDispatcher()
    private val files = InMemoryFileStore()
    private val json = NetworkModule.json()

    private var takes = 0L
    private var fails = false
    private var silent = false
    private var upNext = listOf(card(2))
    private var library = listOf(item(1), item(2))
    private var syncRuns = 0

    private suspend fun <T> list(answer: () -> T): Response<T> {
        val now = answer()
        delay(takes)
        if (silent) throw IOException("timeout")
        return if (fails) Response.error(503, "".toResponseBody("application/json".toMediaType()))
        else Response.success(now)
    }

    private val history = object : WatchHistoryControllerApi by unused<WatchHistoryControllerApi>() {
        override suspend fun getUpNext(limit: Int?): Response<List<UpNextResponse>> = list { upNext }
    }

    private val watchlist = object : WatchlistControllerApi by unused<WatchlistControllerApi>() {
        override suspend fun listWatchlist(
            status: WatchlistControllerApi.StatusListWatchlist?,
            page: Int?,
            size: Int?,
        ): Response<List<WatchlistItemResponse>> = list { library }

        override suspend fun removeFromWatchlist(itemId: Long): Response<Unit> {
            library = library.filterNot { it.id == itemId }
            return Response.success(Unit)
        }
    }

    private val trakt = object : TraktControllerApi by unused<TraktControllerApi>() {
        override suspend fun syncTrakt(): Response<SyncResultResponse> = throw IOException("timeout")

        override suspend fun getTraktStatus(): Response<TraktStatusResponse> {
            val running = syncRuns > 0
            if (running) syncRuns -= 1
            return Response.success(
                TraktStatusResponse(
                    connected = true,
                    recentRuns = emptyList(),
                    watchlistSync = WatchlistSyncResponse(
                        addedHere = 0, addedThere = 0, enabled = false,
                        removedHere = 0, removedThere = 0, running = running,
                    ),
                )
            )
        }
    }

    private val network = WatchGuruRepository(
        titles = unused(), watchlist = watchlist, history = history, me = unused(), servers = unused(),
        streaming = unused(), trakt = trakt, plex = unused(), imports = unused(), notifications = unused(),
        io = main,
    )

    private val repository = OfflineRepository(
        network = network,
        cache = SnapshotCache(files, json),
        queue = MutationQueue(files, json),
        io = main,
        background = CoroutineScope(main),
    )

    private fun home() = HomeViewModel(repository, network, WrapStore(unused<SharedPreferences>()), ProfileEvents())

    private fun library() = LibraryViewModel(repository, ProfileEvents(), LayoutStore(noPreferences()))

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `Up Next shows the last list and then the answer`() = runTest(main) {
        repository.upNext()
        takes = 20_000
        upNext = listOf(card(3))
        val home = home()

        advanceTimeBy(4_999)
        assertEquals(UiState.Loading, home.upNext.value)
        advanceTimeBy(2)
        assertEquals(UiState.Refreshing(listOf(card(2))), home.upNext.value)

        advanceUntilIdle()
        assertEquals(UiState.Content(listOf(card(3))), home.upNext.value)
    }

    @Test
    fun `Up Next keeps the last list when the load fails`() = runTest(main) {
        repository.upNext()
        takes = 6_000
        fails = true
        val home = home()

        advanceUntilIdle()

        assertEquals(UiState.Content(listOf(card(2))), home.upNext.value)
    }

    @Test
    fun `the Library shows the last list and keeps it when the load fails`() = runTest(main) {
        repository.library()
        takes = 6_000
        fails = true
        val screen = library()

        advanceTimeBy(5_001)
        assertEquals(listOf(1L, 2L), (screen.items.value as UiState.Refreshing).stale.map { it.id })
        advanceUntilIdle()

        assertEquals(listOf(1L, 2L), (screen.items.value as UiState.Content).value.map { it.id })
    }

    @Test
    fun `under a filter there is no last list to show`() = runTest(main) {
        repository.library()
        takes = 20_000
        val screen = library()
        screen.setFilter(WatchlistControllerApi.StatusListWatchlist.WATCHLIST)

        advanceTimeBy(10_000)

        assertEquals(UiState.Loading, screen.items.value)
    }

    @Test
    fun `a change to the last list does not leave it standing`() = runTest(main) {
        repository.library()
        // Added on another device since.
        library = library + item(3)
        takes = 20_000
        val screen = library()
        advanceTimeBy(5_001)

        // Cuts short the load under way, so the list is asked for again.
        screen.remove(item(1))
        advanceTimeBy(1)
        assertEquals(listOf(2L), (screen.items.value as UiState.Refreshing).stale.map { it.id })
        advanceUntilIdle()

        assertEquals(listOf(2L, 3L), (screen.items.value as UiState.Content).value.map { it.id })
    }

    @Test
    fun `after a timeout the last list is still not the answer`() = runTest(main) {
        repository.library()
        library = library + item(3)
        takes = 30_000
        silent = true
        val screen = library()
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L), (screen.items.value as UiState.Content).value.map { it.id })

        silent = false
        takes = 100
        screen.returned()
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 3L), (screen.items.value as UiState.Content).value.map { it.id })

        // Now it is: nothing is asked on the next return.
        library = emptyList()
        screen.returned()
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L, 3L), (screen.items.value as UiState.Content).value.map { it.id })
    }

    @Test
    fun `a change after a timeout asks again`() = runTest(main) {
        repository.library()
        library = library + item(3)
        takes = 30_000
        silent = true
        val screen = library()
        advanceUntilIdle()

        silent = false
        screen.remove(item(1))
        advanceUntilIdle()

        assertEquals(listOf(2L, 3L), (screen.items.value as UiState.Content).value.map { it.id })
    }

    @Test
    fun `a list asked for before a title was taken out does not bring it back`() = runTest(main) {
        takes = 10_000
        val read = async { repository.library() }
        advanceTimeBy(5_000)
        repository.removeFromLibrary(1, UsageEvent.MediaType.TV, wasOnWatchlist = false)

        assertEquals(listOf(2L), (read.await() as ApiResult.Success).value.map { it.id })
        assertEquals(listOf(2L), repository.keptLibrary()?.map { it.id })
    }

    @Test
    fun `a title taken out is gone from the last list too`() = runTest(main) {
        repository.library()

        repository.removeFromLibrary(1, UsageEvent.MediaType.TV, wasOnWatchlist = false)

        assertEquals(listOf(2L), repository.keptLibrary()?.map { it.id })
    }

    @Test
    fun `a Trakt sync that outlasts the request is followed`() = runTest(main) {
        val screen = TraktViewModel(network, TraktCallbacks(), ProfileEvents())
        advanceUntilIdle()
        syncRuns = 3

        screen.syncNow()
        advanceUntilIdle()

        assertNull(screen.error.value)
        assertEquals(0, syncRuns)
    }

    @Test
    fun `a Trakt sync that never started is said to have failed`() = runTest(main) {
        val screen = TraktViewModel(network, TraktCallbacks(), ProfileEvents())
        advanceUntilIdle()

        screen.syncNow()
        advanceUntilIdle()

        assertTrue(screen.error.value != null)
    }

    private fun card(episode: Long) = UpNextResponse(
        airedEpisodes = 10, nextEpisodeCode = "S01E0$episode", nextEpisodeId = episode,
        primaryTitle = "Severance", titleId = 9, watchedEpisodes = episode.toInt() - 1,
    )

    private fun item(id: Long) = WatchlistItemResponse(
        addedAt = OffsetDateTime.parse("2026-12-01T12:00:00Z"),
        favorite = false,
        id = id,
        priority = 0,
        status = WatchlistItemResponse.Status.WATCHLIST,
        title = TitleResponse(
            availability = emptyList(), genres = emptyList(), id = id, primaryTitle = "Title $id",
            providerId = id, titleType = TitleResponse.TitleType.TV_SERIES,
        ),
    )
}

/** Nothing was ever chosen on this device. */
private fun noPreferences(): SharedPreferences = Proxy.newProxyInstance(
    SharedPreferences::class.java.classLoader,
    arrayOf(SharedPreferences::class.java),
) { _, _, _ -> null } as SharedPreferences

/** An API the tests never ask. */
@Suppress("UNCHECKED_CAST")
private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
    T::class.java.classLoader,
    arrayOf(T::class.java),
) { _, method, _ -> throw IOException("${method.name} is not asked here") } as T
