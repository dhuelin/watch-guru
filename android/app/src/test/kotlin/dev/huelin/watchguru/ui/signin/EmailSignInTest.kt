package dev.huelin.watchguru.ui.signin

import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.apis.AuthenticationApi
import dev.huelin.watchguru.api.models.ExchangeToken
import dev.huelin.watchguru.api.models.PasswordCredentials
import dev.huelin.watchguru.api.models.PasswordReset
import dev.huelin.watchguru.api.models.PasswordResetRequest
import dev.huelin.watchguru.api.models.RefreshSession
import dev.huelin.watchguru.api.models.SessionResponse
import dev.huelin.watchguru.api.models.VerifyEmail
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.time.OffsetDateTime

/** The email and password flow (#213): steps, what the button allows, and the server's codes in words. */
@OptIn(ExperimentalCoroutinesApi::class)
class EmailSignInTest {

    private class Auth : AuthenticationApi {
        var signUps = 0
        var verifyAnswer: Response<SessionResponse> = Response.success(session())

        override suspend fun createSession(exchangeToken: ExchangeToken): Response<SessionResponse> = error("unused")
        override suspend fun refreshSession(refreshSession: RefreshSession): Response<SessionResponse> = error("unused")
        override suspend fun endSession(refreshSession: RefreshSession): Response<Unit> = error("unused")
        override suspend fun signUpWithPassword(passwordCredentials: PasswordCredentials): Response<Unit> {
            signUps++
            return Response.success(202, Unit)
        }
        override suspend fun verifyEmail(verifyEmail: VerifyEmail) = verifyAnswer
        override suspend fun signInWithPassword(passwordCredentials: PasswordCredentials): Response<SessionResponse> =
            Response.error(401, problem("invalid_credentials"))
        override suspend fun requestPasswordReset(passwordResetRequest: PasswordResetRequest): Response<Unit> =
            Response.success(202, Unit)
        override suspend fun resetPassword(passwordReset: PasswordReset): Response<SessionResponse> = error("unused")
    }

    private fun flow(auth: Auth, scope: TestScope, onFinish: (SessionRepository.SignedIn) -> Unit = {}) = EmailSignIn(
        SessionRepository(auth, Dispatchers.Unconfined),
        TestScope(UnconfinedTestDispatcher(scope.testScheduler)),
    ) { onFinish(it) }

    @Test
    fun `signing up moves to the code and keeps the password for a resend`() = runTest {
        val auth = Auth()
        val flow = flow(auth, this)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail(" someone@example.com ")
        flow.onPassword("1234567")
        assertFalse(flow.state.value.canSubmit)
        flow.onPassword("12345678")
        flow.submit()

        assertEquals(EmailSignIn.Step.VERIFY, flow.state.value.step)
        assertEquals("12345678", flow.state.value.password)
        flow.resendCode()
        assertEquals(2, auth.signUps)
        assertEquals(R.string.email_signin_code_resent, flow.state.value.notice)
    }

    @Test
    fun `a right code finishes with the session`() = runTest {
        var finished: SessionRepository.SignedIn? = null
        val flow = flow(Auth(), this) { finished = it }
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        flow.onCode("12 34 56 78")
        assertEquals("123456", flow.state.value.code)
        flow.submit()

        assertEquals("access", finished?.tokens?.accessToken)
        assertTrue(finished?.newAccount == true)
    }

    @Test
    fun `a refusal shows the server's reason in words`() = runTest {
        val flow = flow(Auth(), this)
        flow.onEmail("someone@example.com")
        flow.onPassword("wrong")
        flow.submit()

        assertEquals(R.string.email_signin_error_invalid_credentials, flow.state.value.error)
        assertFalse(flow.state.value.busy)
    }

    @Test
    fun `every server code has its own words`() {
        val codes = listOf(
            "invalid_email", "weak_password", "invalid_code", "invalid_credentials",
            "too_many_attempts", "account_conflict",
        )
        val messages = codes.map { EmailSignIn.message(ApiResult.Failure.Unexpected(400, it)) }
        assertEquals(codes.size, messages.toSet().size)
        messages.forEach { assertNotEquals(R.string.email_signin_error_generic, it) }
        assertEquals(R.string.error_offline, EmailSignIn.message(ApiResult.Failure.Offline))
    }

    private companion object {
        fun session() = SessionResponse(
            accessToken = "access",
            tokenType = "Bearer",
            expiresIn = 900,
            refreshToken = "refresh",
            refreshTokenExpiresAt = OffsetDateTime.parse("2027-01-01T00:00:00Z"),
            newAccount = true,
        )

        fun problem(code: String) =
            """{"status":401,"code":"$code"}""".toResponseBody("application/problem+json".toMediaType())
    }
}
