package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.apis.SocialControllerApi
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.api.models.Visibility
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response
import java.lang.reflect.Proxy

/** The remembered Friends status behind the title screen (#184). */
class SocialStatusMemoTest {

    private var clock = 0L
    private var statusCalls = 0

    /** Runs while a status read is on its way, as another screen might. */
    private var duringRead: () -> Unit = {}

    /** Answers the next status reads with this HTTP code instead. */
    private var failWith: Int? = null

    /** Answers only what these tests call; a suspend call may return its value directly. */
    private val api = Proxy.newProxyInstance(
        SocialControllerApi::class.java.classLoader,
        arrayOf(SocialControllerApi::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getSocialStatus" -> {
                statusCalls++
                duringRead()
                val code = failWith
                if (code != null) {
                    Response.error<SocialStatusResponse>(code, "".toResponseBody())
                } else {
                    Response.success(SocialStatusResponse(enabled = true, guidelinesUrl = "u", guidelinesVersion = statusCalls))
                }
            }
            "deleteSocialProfile" -> Response.success(Unit)
            "saveSocialProfile" -> Response.error<Unit>(500, "".toResponseBody())
            else -> error("not expected: ${method.name}")
        }
    } as SocialControllerApi

    private val quizzes = Proxy.newProxyInstance(
        QuizControllerApi::class.java.classLoader,
        arrayOf(QuizControllerApi::class.java),
    ) { _, method, _ -> error("not expected: ${method.name}") } as QuizControllerApi

    private val repository = SocialRepository(api, quizzes, Dispatchers.Unconfined, now = { clock })

    private fun SocialRepository.version(): Int = runBlocking {
        (recentStatus() as ApiResult.Success).value.guidelinesVersion
    }

    @Test
    fun `remembers a fresh answer and asks again once it is old`() {
        assertEquals(1, repository.version())
        clock += SocialRepository.STATUS_MAX_AGE_MILLIS - 1
        assertEquals(1, repository.version())
        clock += 1
        assertEquals(2, repository.version())
        assertEquals(2, statusCalls)
    }

    @Test
    fun `a direct read refreshes what is remembered`() {
        runBlocking { repository.status() }
        runBlocking { repository.status() }
        assertEquals(2, repository.version())
        assertEquals(2, statusCalls)
    }

    @Test
    fun `leaving and signing out forget it`() {
        assertEquals(1, repository.version())
        runBlocking { repository.leave() }
        assertEquals(2, repository.version())
        repository.forgetStatus()
        assertEquals(3, repository.version())
    }

    @Test
    fun `a read on its way when the status is forgotten is not remembered`() {
        duringRead = { repository.forgetStatus() }
        assertEquals(1, repository.version())
        duringRead = {}
        assertEquals(2, repository.version())
    }

    @Test
    fun `a failed read is not remembered`() {
        failWith = 500
        runBlocking { repository.recentStatus() }
        failWith = null
        assertEquals(2, repository.version())
    }

    @Test
    fun `saving the profile forgets it, even when the save fails`() {
        assertEquals(1, repository.version())
        runBlocking { repository.saveProfile("h", "n", Visibility.EVERYONE, null, false, false) }
        assertEquals(2, repository.version())
    }
}
