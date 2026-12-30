package dev.huelin.watchguru.ui.detail

import androidx.lifecycle.SavedStateHandle
import dev.huelin.watchguru.api.apis.TitleControllerApi
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import dev.huelin.watchguru.ui.navigation.TitleId
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/** A title's address on the web, shared and opened (#466). */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkedTitleTest {

    private var online = true
    private val asked = mutableListOf<Pair<TitleControllerApi.TitleTypeImportTitle, Long>>()

    private val titles = object : TitleControllerApi by unused<TitleControllerApi>() {
        override suspend fun importTitle(
            titleType: TitleControllerApi.TitleTypeImportTitle,
            providerId: Long,
            language: String?,
        ): Response<TitleResponse> {
            asked += titleType to providerId
            if (!online) throw IOException("no route to host")
            return Response.success(
                TitleResponse(
                    availability = emptyList(), genres = emptyList(), id = 7, primaryTitle = "Severance",
                    providerId = providerId, titleType = TitleResponse.TitleType.TV_SERIES,
                ),
            )
        }
    }

    private fun viewModel(kind: String, id: Long) = LinkedTitleViewModel(
        WatchGuruRepository(
            titles = titles, watchlist = unused(), history = unused(), me = unused(), servers = unused(),
            streaming = unused(), trakt = unused(), plex = unused(), imports = unused(), notifications = unused(),
            io = Dispatchers.Unconfined,
        ),
        SavedStateHandle(mapOf(Routes.ARG_TITLE_KIND to kind, Routes.ARG_PROVIDER_ID to id)),
    )

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `the address is TMDB's kind and number`() {
        assertEquals("https://watchguru.moonwiselabs.com/t/tv/95396", titleUrl(TitleResponse.TitleType.TV_SERIES, 95396))
        assertEquals("https://watchguru.moonwiselabs.com/t/movie/949", titleUrl(TitleResponse.TitleType.MOVIE, 949))
        assertNull(titleUrl(TitleResponse.TitleType.unknown_default_open_api, 1))
    }

    @Test
    fun `a link opens our title, not one that happens to have TMDB's number`() {
        assertEquals(UiState.Content(TitleId(7)), viewModel("tv", 95396).title.value)
        viewModel("movie", 949)
        assertEquals(
            listOf(
                TitleControllerApi.TitleTypeImportTitle.TV_SERIES to 95396L,
                TitleControllerApi.TitleTypeImportTitle.MOVIE to 949L,
            ),
            asked,
        )
    }

    @Test
    fun `without a network it says so, and trying again opens it`() {
        online = false
        val viewModel = viewModel("tv", 95396)
        assertEquals(UiState.Error(ApiResult.Failure.Offline), viewModel.title.value)
        online = true
        viewModel.resolve()
        assertEquals(UiState.Content(TitleId(7)), viewModel.title.value)
    }

    @Test
    fun `a kind there is none of asks nobody`() {
        assertEquals(UiState.Error(ApiResult.Failure.NotFound), viewModel("person", 1).title.value)
        assertEquals(0, asked.size)
    }

    private inline fun <reified T : Any> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not used here")
        } as T
}
