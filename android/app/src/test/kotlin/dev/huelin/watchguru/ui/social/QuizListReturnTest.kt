package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.apis.SocialControllerApi
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.UiState
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/** Coming back to the quiz list from a quiz keeps the place in it (#555). */
@OptIn(ExperimentalCoroutinesApi::class)
class QuizListReturnTest {

    private val main = StandardTestDispatcher()

    /** 70 quizzes: two full pages and one of ten. */
    private var quizzes = (1L..70L).map { quiz(it) }
    private var offline = false
    private val asked = mutableListOf<Int>()

    private val quizApi = object : QuizControllerApi by unused<QuizControllerApi>() {
        override suspend fun listQuizzes(
            titleId: Long?,
            page: Int?,
            sort: QuizControllerApi.SortListQuizzes?,
            difficulty: QuizControllerApi.DifficultyListQuizzes?,
        ): Response<List<QuizSummaryResponse>> {
            asked += page ?: 0
            if (offline) throw IOException("offline")
            return Response.success(quizzes.drop((page ?: 0) * 30).take(30))
        }
    }

    private val socialApi = object : SocialControllerApi by unused<SocialControllerApi>() {
        override suspend fun getSocialStatus() = throw IOException("not asked here")
    }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun list() = QuizListViewModel(SavedStateHandle(), SocialRepository(socialApi, quizApi, main, now = { 0L }))

    private fun QuizListViewModel.shown() =
        (items.value as? UiState.Content)?.value.orEmpty()

    @Test
    fun `every page shown is read again, with the score taken meanwhile`() = runTest(main) {
        val list = list()
        advanceUntilIdle()
        list.loadMore()
        advanceUntilIdle()
        assertEquals(60, list.shown().size)

        quizzes = quizzes.map { if (it.id == 45L) it.copy(yourScore = 7) else it }
        list.returned()
        advanceUntilIdle()

        assertEquals((1L..60L).toList(), list.shown().map { it.id })
        assertEquals(7, list.shown()[44].yourScore)
        // And the list goes on from there.
        list.loadMore()
        advanceUntilIdle()
        assertEquals(70, list.shown().size)
        assertEquals(listOf(0, 1, 0, 1, 2), asked)
    }

    @Test
    fun `a pull starts over with the first page`() = runTest(main) {
        val list = list()
        advanceUntilIdle()
        list.loadMore()
        advanceUntilIdle()

        list.load()
        advanceUntilIdle()

        assertEquals(30, list.shown().size)
    }

    @Test
    fun `offline, what is shown stays and so does its next page`() = runTest(main) {
        val list = list()
        advanceUntilIdle()
        list.loadMore()
        advanceUntilIdle()

        offline = true
        list.returned()
        advanceUntilIdle()
        assertEquals(60, list.shown().size)

        offline = false
        list.loadMore()
        advanceUntilIdle()
        assertEquals(70, list.shown().size)
    }

    @Test
    fun `offline, an empty list stays an empty list`() = runTest(main) {
        quizzes = emptyList()
        val list = list()
        advanceUntilIdle()
        assertEquals(UiState.Empty, list.items.value)

        offline = true
        list.returned()
        advanceUntilIdle()
        assertEquals(UiState.Empty, list.items.value)
    }

    @Test
    fun `the next page asked for while the list is read again comes after it`() = runTest(main) {
        val list = list()
        advanceUntilIdle()

        list.loadMore()
        runCurrent()
        list.returned()
        advanceUntilIdle()
        assertEquals(60, list.shown().size)

        list.returned()
        list.loadMore()
        advanceUntilIdle()
        assertEquals(70, list.shown().size)
    }

    @Test
    fun `the next page asked for is not forgotten over two returns`() = runTest(main) {
        val list = list()
        advanceUntilIdle()

        list.loadMore()
        runCurrent()
        list.returned()
        list.returned()
        advanceUntilIdle()
        assertEquals(60, list.shown().size)
    }

    private fun quiz(id: Long) = QuizSummaryResponse(
        createdAt = OffsetDateTime.parse("2026-12-01T20:00:00Z"),
        difficulty = QuizSummaryResponse.Difficulty.entries.first(),
        hidden = false,
        id = id,
        mine = false,
        official = true,
        questionCount = 10,
        ratingCount = 0,
        spoilerRisk = false,
        takers = 0,
        title = "Quiz $id",
        titleType = QuizSummaryResponse.TitleType.entries.first(),
        tmdbId = id,
    )

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        } as T
}
