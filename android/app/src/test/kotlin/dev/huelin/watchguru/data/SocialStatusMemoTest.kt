package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.apis.SocialControllerApi
import dev.huelin.watchguru.api.models.SocialStatusResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response
import java.lang.reflect.Proxy

/** The remembered Friends status behind the title screen (#184). */
class SocialStatusMemoTest {

    private var clock = 0L
    private var statusCalls = 0

    /** Answers only what these tests call; a suspend call may return its value directly. */
    private val api = Proxy.newProxyInstance(
        SocialControllerApi::class.java.classLoader,
        arrayOf(SocialControllerApi::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getSocialStatus" -> {
                statusCalls++
                Response.success(SocialStatusResponse(enabled = true, guidelinesUrl = "u", guidelinesVersion = statusCalls))
            }
            "deleteSocialProfile" -> Response.success(Unit)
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
}
