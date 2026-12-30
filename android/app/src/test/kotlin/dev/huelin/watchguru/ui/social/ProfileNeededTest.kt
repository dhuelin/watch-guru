package dev.huelin.watchguru.ui.social

import androidx.lifecycle.SavedStateHandle
import dev.huelin.watchguru.api.apis.QuizControllerApi
import dev.huelin.watchguru.api.apis.SocialControllerApi
import dev.huelin.watchguru.api.models.SocialProfileResponse
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.data.SocialCodes
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.data.socialCode
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.navigation.Routes
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/** A profile link opened by somebody without a profile of their own (#428, #572). */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileNeededTest {

    private val main = StandardTestDispatcher()

    /** What the server says about the caller; null when it cannot be reached. */
    private var status: SocialStatusResponse? = null

    private val socialApi = object : SocialControllerApi by unused<SocialControllerApi>() {
        override suspend fun getSocialProfile(handle: String): Response<SocialProfileResponse> =
            Response.error(409, """{"code": "${SocialCodes.PROFILE_REQUIRED}"}""".toResponseBody())

        override suspend fun getSocialStatus(): Response<SocialStatusResponse> =
            Response.success(status ?: throw IOException("offline"))
    }

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun opened() = UserProfileViewModel(
        SavedStateHandle(mapOf(Routes.ARG_HANDLE to "alice")),
        SocialRepository(socialApi, unused<QuizControllerApi>(), main, now = { 0L }),
    )

    private fun barred(banned: Boolean?) =
        SocialStatusResponse(enabled = true, guidelinesUrl = "u", guidelinesVersion = 1, banned = banned)

    @Test
    fun `an account barred from Friends is told so, not invited`() = runTest(main) {
        status = barred(true)
        val screen = opened()
        advanceUntilIdle()
        assertEquals(true, screen.banned.value)
        assertEquals(SocialCodes.PROFILE_REQUIRED, (screen.profile.value as UiState.Error).failure.socialCode)
    }

    @Test
    fun `coming back, the answer is asked for again and kept when there is none`() = runTest(main) {
        status = barred(true)
        val screen = opened()
        advanceUntilIdle()

        status = null
        screen.returned()
        advanceUntilIdle()
        assertEquals(true, screen.banned.value)

        status = barred(false)
        screen.returned()
        advanceUntilIdle()
        assertEquals(false, screen.banned.value)
    }

    @Test
    fun `anybody else is invited, also when their status is not known`() = runTest(main) {
        for (answer in listOf(barred(false), barred(null), null)) {
            status = answer
            val screen = opened()
            advanceUntilIdle()
            assertEquals(false, screen.banned.value)
            assertEquals(SocialCodes.PROFILE_REQUIRED, (screen.profile.value as UiState.Error).failure.socialCode)
        }
    }

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("${method.name} is not expected")
        } as T
}
