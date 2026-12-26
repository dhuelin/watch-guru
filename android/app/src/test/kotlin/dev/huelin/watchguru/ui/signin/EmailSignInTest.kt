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
        var verified: VerifyEmail? = null

        override suspend fun createSession(exchangeToken: ExchangeToken): Response<SessionResponse> = error("unused")
        override suspend fun refreshSession(refreshSession: RefreshSession): Response<SessionResponse> = error("unused")
        override suspend fun endSession(refreshSession: RefreshSession): Response<Unit> = error("unused")
        override suspend fun signUpWithPassword(passwordCredentials: PasswordCredentials): Response<Unit> {
            signUps++
            return Response.success(202, Unit)
        }
        override suspend fun verifyEmail(verifyEmail: VerifyEmail): Response<SessionResponse> {
            verified = verifyEmail
            return verifyAnswer
        }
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
        val auth = Auth()
        val flow = flow(auth, this) { finished = it }
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        flow.onCode("12 34 56 78")
        assertEquals("123456", flow.state.value.code)
        flow.submit()

        assertEquals("access", finished?.tokens?.accessToken)
        assertTrue(finished?.newAccount == true)
        // The code goes back with the address and the password the sign-up was started with.
        assertEquals(
            VerifyEmail(email = "someone@example.com", code = "123456", password = "a long password"),
            auth.verified,
        )
    }

    @Test
    fun `when the server takes no more codes, confirming and asking again both rest`() = runTest {
        val auth = Auth().apply { verifyAnswer = Response.error(429, problem("too_many_wrong_codes")) }
        val flow = flow(auth, this)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        flow.onCode("123456")
        assertTrue(flow.state.value.canSubmit)
        assertTrue(flow.state.value.canResend)
        flow.submit()

        assertEquals(R.string.email_signin_error_too_many_wrong_codes, flow.state.value.error)
        assertFalse(flow.state.value.canSubmit)
        assertFalse(flow.state.value.canResend)
        // Typing another code changes neither, and the reason stays in view.
        flow.onCode("654321")
        assertFalse(flow.state.value.canSubmit)
        assertEquals(R.string.email_signin_error_too_many_wrong_codes, flow.state.value.error)
        flow.resendCode()
        assertEquals(1, auth.signUps)
        // Starting over is a new start.
        flow.show(EmailSignIn.Step.SIGN_IN)
        assertFalse(flow.state.value.codesRefused)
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
            "too_many_attempts", "too_many_wrong_codes", "account_conflict",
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
