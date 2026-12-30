package dev.huelin.watchguru.ui.home

import dev.huelin.watchguru.api.apis.WatchlistControllerApi
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.WatchGuruRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.OffsetDateTime

/** What an empty Up Next offers to start (#416). */
@OptIn(ExperimentalCoroutinesApi::class)
class StartWatchingViewModelTest {

    private val main = StandardTestDispatcher()

    private val events = ProfileEvents()
    private var saved = listOf<WatchlistItemResponse>()
    private var online = true
    private val asked = mutableListOf<WatchlistControllerApi.StatusListWatchlist?>()

    private val watchlist = object : WatchlistControllerApi by unused<WatchlistControllerApi>() {
        override suspend fun listWatchlist(
            status: WatchlistControllerApi.StatusListWatchlist?,
            page: Int?,
            size: Int?,
        ): Response<List<WatchlistItemResponse>> {
            if (!online) throw IOException("no route to host")
            asked += status
            return Response.success(saved)
        }
    }

    private fun viewModel() = StartWatchingViewModel(
        WatchGuruRepository(
            titles = unused(), watchlist = watchlist, history = unused(), me = unused(), servers = unused(),
            streaming = unused(), trakt = unused(), plex = unused(), imports = unused(), notifications = unused(),
            io = Dispatchers.Unconfined,
        ),
        events,
    )

    private fun saved(
        id: Long,
        type: TitleResponse.TitleType = TitleResponse.TitleType.TV_SERIES,
        begins: LocalDate? = null,
    ) = WatchlistItemResponse(
        addedAt = OffsetDateTime.parse("2026-12-01T12:00:00Z"),
        favorite = false,
        id = 100 + id,
        priority = 0,
        status = WatchlistItemResponse.Status.WATCHLIST,
        title = TitleResponse(
            availability = emptyList(), genres = emptyList(), id = id, primaryTitle = "Title $id",
            providerId = id, titleType = type, releaseDate = begins,
        ),
    )

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `nothing from before the taste setup is said after it`() = runTest(main) {
        val viewModel = viewModel()
        viewModel.load()
        advanceUntilIdle()
        assertEquals(emptyList<TitleResponse>(), viewModel.series.value)

        saved = listOf(saved(1))
        events.profileChanged()
        advanceUntilIdle()
        assertNull(viewModel.series.value)

        viewModel.load()
        advanceUntilIdle()
        assertEquals(listOf(1L), viewModel.series.value?.map { it.id })
    }

    @Test
    fun `offers the series on the Watchlist, not its films`() = runTest(main) {
        saved = listOf(saved(1), saved(2, TitleResponse.TitleType.MOVIE), saved(3))
        val viewModel = viewModel()
        assertNull(viewModel.series.value)

        viewModel.load()
        advanceUntilIdle()

        assertEquals(listOf(1L, 3L), viewModel.series.value?.map { it.id })
        assertEquals(listOf(WatchlistControllerApi.StatusListWatchlist.WATCHLIST), asked.toList())
    }

    @Test
    fun `leaves out what has not begun`() = runTest(main) {
        saved = listOf(saved(1, begins = LocalDate.now().plusDays(1)), saved(2, begins = LocalDate.now()), saved(3))
        val viewModel = viewModel()
        viewModel.load()
        advanceUntilIdle()

        assertEquals(listOf(2L, 3L), viewModel.series.value?.map { it.id })
    }

    @Test
    fun `without an answer the screen still settles, and keeps what it had`() = runTest(main) {
        online = false
        val viewModel = viewModel()
        viewModel.load()
        advanceUntilIdle()
        assertEquals(emptyList<TitleResponse>(), viewModel.series.value)

        online = true
        saved = listOf(saved(1))
        viewModel.load()
        advanceUntilIdle()
        online = false
        viewModel.load()
        advanceUntilIdle()

        assertEquals(listOf(1L), viewModel.series.value?.map { it.id })
    }

    private inline fun <reified T : Any> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            throw UnsupportedOperationException(method.name)
        } as T
}
