package dev.huelin.watchguru.ui.signin

import androidx.lifecycle.SavedStateHandle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.apis.AuthenticationApi
import dev.huelin.watchguru.api.models.ExchangeToken
import dev.huelin.watchguru.api.models.PasswordCredentials
import dev.huelin.watchguru.api.models.PasswordReset
import dev.huelin.watchguru.api.models.PasswordResetRequest
import dev.huelin.watchguru.api.models.PasswordSignUp
import dev.huelin.watchguru.api.models.RefreshSession
import dev.huelin.watchguru.api.models.SessionResponse
import dev.huelin.watchguru.api.models.VerifyEmail
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.DeviceProof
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
        val signUps = mutableListOf<PasswordSignUp>()
        var signUpAnswer: Response<Unit> = Response.success(202, Unit)
        var verifyAnswer: Response<SessionResponse> = Response.success(session())
        var verified: VerifyEmail? = null
        val resetsAsked = mutableListOf<PasswordResetRequest>()
        var reset: PasswordReset? = null

        override suspend fun createSession(exchangeToken: ExchangeToken): Response<SessionResponse> = error("unused")
        override suspend fun refreshSession(refreshSession: RefreshSession): Response<SessionResponse> = error("unused")
        override suspend fun endSession(refreshSession: RefreshSession): Response<Unit> = error("unused")
        override suspend fun signUpWithPassword(passwordSignUp: PasswordSignUp): Response<Unit> {
            signUps += passwordSignUp
            return signUpAnswer
        }
        override suspend fun verifyEmail(verifyEmail: VerifyEmail): Response<SessionResponse> {
            verified = verifyEmail
            return verifyAnswer
        }
        override suspend fun signInWithPassword(passwordCredentials: PasswordCredentials): Response<SessionResponse> =
            Response.error(401, problem("invalid_credentials"))
        override suspend fun requestPasswordReset(passwordResetRequest: PasswordResetRequest): Response<Unit> {
            resetsAsked += passwordResetRequest
            return Response.success(202, Unit)
        }
        override suspend fun resetPassword(passwordReset: PasswordReset): Response<SessionResponse> {
            reset = passwordReset
            return Response.success(session())
        }
    }

    private fun flow(
        auth: Auth,
        scope: TestScope,
        proof: DeviceProof = DeviceProof.make(),
        resendPause: Int = 0,
        now: () -> Long = { scope.testScheduler.currentTime },
        saved: PendingEmailCode = PendingEmailCode(SavedStateHandle()),
        waiting: PendingEmailCode.Waiting? = null,
        onFinish: (SessionRepository.SignedIn) -> Unit = {},
    ) = EmailSignIn(
        SessionRepository(auth, Dispatchers.Unconfined),
        TestScope(UnconfinedTestDispatcher(scope.testScheduler)),
        waiting,
        if (waiting != null) DeviceProof(waiting.verifier) else proof,
        resendPause,
        now,
        keep = { if (it == null) saved.clear() else saved.save(it) },
    ) { onFinish(it) }

    /** What the view model gets back after the process was ended. */
    private fun SavedStateHandle.restored() = SavedStateHandle(keys().associateWith { get<Any>(it) })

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
        assertEquals(2, auth.signUps.size)
        assertEquals(R.string.email_signin_code_resent, flow.state.value.notice)
    }

    @Test
    fun `a right code finishes with the session`() = runTest {
        var finished: SessionRepository.SignedIn? = null
        val auth = Auth()
        val flow = flow(auth, this, RFC_PROOF) { finished = it }
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        flow.onCode("12 34 56 78")
        assertEquals("123456", flow.state.value.code)
        flow.submit()

        assertEquals("access", finished?.tokens?.accessToken)
        assertTrue(finished?.newAccount == true)
        // Asking for the code shows the server only the challenge.
        assertEquals(
            listOf(PasswordSignUp(challenge = RFC_CHALLENGE, email = "someone@example.com", password = "a long password")),
            auth.signUps,
        )
        // The code goes back with the address, the password the sign-up was started with, and the verifier.
        assertEquals(
            VerifyEmail(
                email = "someone@example.com",
                code = "123456",
                password = "a long password",
                verifier = RFC_PROOF.verifier,
            ),
            auth.verified,
        )
    }

    @Test
    fun `a code asked for again belongs to the same flow`() = runTest {
        val auth = Auth()
        val flow = flow(auth, this)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        flow.resendCode()
        flow.onCode("123456")
        flow.submit()

        // Either mail's code works: both were asked for with the challenge of the verifier that goes back.
        assertEquals(2, auth.signUps.size)
        assertEquals(1, auth.signUps.map { it.challenge }.toSet().size)
        assertEquals(auth.signUps.first().challenge, DeviceProof(auth.verified!!.verifier).challenge)
    }

    @Test
    fun `a new password goes back with the proof its code was asked with`() = runTest {
        var finished: SessionRepository.SignedIn? = null
        val auth = Auth()
        val flow = flow(auth, this, RFC_PROOF) { finished = it }
        flow.show(EmailSignIn.Step.FORGOT)
        flow.onEmail("someone@example.com")
        flow.submit()
        assertEquals(EmailSignIn.Step.RESET, flow.state.value.step)
        flow.resendCode()
        flow.onCode("654321")
        flow.onPassword("a new password")
        flow.submit()

        val asked = PasswordResetRequest(challenge = RFC_CHALLENGE, email = "someone@example.com")
        assertEquals(listOf(asked, asked), auth.resetsAsked)
        assertEquals(
            PasswordReset(
                email = "someone@example.com",
                code = "654321",
                password = "a new password",
                verifier = RFC_PROOF.verifier,
            ),
            auth.reset,
        )
        assertEquals("access", finished?.tokens?.accessToken)
    }

    @Test
    fun `two flows never share a proof`() = runTest {
        val auth = Auth()
        repeat(2) {
            val flow = flow(auth, this)
            flow.show(EmailSignIn.Step.SIGN_UP)
            flow.onEmail("someone@example.com")
            flow.onPassword("a long password")
            flow.submit()
        }

        assertNotEquals(auth.signUps[0].challenge, auth.signUps[1].challenge)
    }

    @Test
    fun `a spent code says to ask for a new one, and a new one can be asked for`() = runTest {
        val auth = Auth().apply { verifyAnswer = Response.error(429, problem("too_many_attempts")) }
        val flow = flow(auth, this)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        flow.onCode("123456")
        flow.submit()

        assertEquals(EmailSignIn.Message(R.string.email_signin_error_too_many_attempts), flow.state.value.error)
        assertTrue(flow.state.value.canResend)
        flow.resendCode()
        assertEquals(2, auth.signUps.size)
        assertEquals(R.string.email_signin_code_resent, flow.state.value.notice)
        // The new code can be tried.
        flow.onCode("654321")
        assertTrue(flow.state.value.canSubmit)
    }

    @Test
    fun `an address that was sent its share of codes is told so, and stays where it is`() = runTest {
        val auth = Auth().apply { signUpAnswer = Response.error(429, problem("too_many_codes")) }
        val flow = flow(auth, this)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()

        assertEquals(EmailSignIn.Step.SIGN_UP, flow.state.value.step)
        assertEquals(EmailSignIn.Message(R.string.email_signin_error_too_many_codes), flow.state.value.error)
        assertFalse(flow.state.value.busy)
    }

    @Test
    fun `when no further code is sent, the one already here can still be confirmed`() = runTest {
        var finished: SessionRepository.SignedIn? = null
        val auth = Auth()
        val flow = flow(auth, this) { finished = it }
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        auth.signUpAnswer = Response.error(429, problem("too_many_codes"))
        flow.resendCode()

        assertEquals(EmailSignIn.Step.VERIFY, flow.state.value.step)
        assertEquals(
            EmailSignIn.Message(R.string.email_signin_error_too_many_codes, more = R.string.email_signin_code_still_works),
            flow.state.value.error,
        )
        flow.onCode("123456")
        assertTrue(flow.state.value.canSubmit)
        flow.submit()
        assertEquals("access", finished?.tokens?.accessToken)
    }

    @Test
    fun `a refusal shows the server's reason in words`() = runTest {
        val flow = flow(Auth(), this)
        flow.onEmail("someone@example.com")
        flow.onPassword("wrong")
        flow.submit()

        assertEquals(EmailSignIn.Message(R.string.email_signin_error_invalid_credentials), flow.state.value.error)
        assertFalse(flow.state.value.busy)
    }

    @Test
    fun `every server code has its own words`() {
        val codes = listOf(
            "invalid_email", "weak_password", "invalid_code", "invalid_credentials",
            "too_many_attempts", "too_many_codes", "account_conflict",
        )
        val messages = codes.map { EmailSignIn.message(ApiResult.Failure.Unexpected(400, it)) }
        assertEquals(codes.size, messages.toSet().size)
        messages.forEach { assertNotEquals(R.string.email_signin_error_generic, it.text) }
        assertEquals(R.string.error_offline, EmailSignIn.message(ApiResult.Failure.Offline).text)
        // Too many wrong passwords and too many wrong codes are the same code from the server, and need different words.
        assertEquals(
            R.string.email_signin_error_too_many_sign_in,
            EmailSignIn.message(ApiResult.Failure.Unexpected(429, "too_many_attempts"), EmailSignIn.Step.SIGN_IN).text,
        )
    }

    private fun paused(code: String, seconds: Long, step: EmailSignIn.Step) =
        EmailSignIn.message(ApiResult.Failure.Unexpected(429, code, retryAfter = seconds), step)

    @Test
    fun `a pause says how long, rounded up`() {
        val minutes = R.plurals.email_signin_error_too_many_sign_in_minutes
        val hours = R.plurals.email_signin_error_too_many_sign_in_hours
        val expected = mapOf(
            1L to EmailSignIn.Message(minutes, 1),
            61L to EmailSignIn.Message(minutes, 2),
            14 * 60L to EmailSignIn.Message(minutes, 15),
            15 * 60L to EmailSignIn.Message(minutes, 15),
            56 * 60L to EmailSignIn.Message(hours, 1),
            61 * 60L to EmailSignIn.Message(hours, 2),
            24 * 3600L to EmailSignIn.Message(hours, 24),
        )
        expected.forEach { (seconds, message) ->
            assertEquals(message, paused("too_many_attempts", seconds, EmailSignIn.Step.SIGN_IN))
        }
        // Only on the code step is there a code that still works.
        val codes = R.plurals.email_signin_error_too_many_codes_minutes
        assertEquals(EmailSignIn.Message(codes, 20), paused("too_many_codes", 1200, EmailSignIn.Step.SIGN_UP))
        assertEquals(
            EmailSignIn.Message(codes, 20, R.string.email_signin_code_still_works),
            paused("too_many_codes", 1200, EmailSignIn.Step.VERIFY),
        )
    }

    @Test
    fun `the wait is read from the answer`() = runTest {
        val auth = Auth().apply {
            signUpAnswer = tooManyCodes(retryAfter = "7200")
        }
        val flow = flow(auth, this)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()

        assertEquals(
            EmailSignIn.Message(R.plurals.email_signin_error_too_many_codes_hours, 2),
            flow.state.value.error,
        )
    }

    @Test
    fun `the last digit confirms a sign-up, but not a new password`() = runTest {
        var finished = 0
        val auth = Auth()
        val signUp = flow(auth, this) { finished++ }
        signUp.show(EmailSignIn.Step.SIGN_UP)
        signUp.onEmail("someone@example.com")
        signUp.onPassword("a long password")
        signUp.submit()
        signUp.enterCode("12345")
        assertEquals(0, finished)
        signUp.enterCode("123456")
        assertEquals(1, finished)

        val reset = flow(auth, this) { finished++ }
        reset.show(EmailSignIn.Step.FORGOT)
        reset.onEmail("someone@example.com")
        reset.submit()
        reset.onPassword("a new password")
        reset.enterCode("123456")
        assertEquals(1, finished)
    }

    @Test
    fun `another code waits a moment, unless the last one is spent`() = runTest {
        val auth = Auth().apply { verifyAnswer = Response.error(429, problem("too_many_attempts")) }
        val flow = flow(auth, this, resendPause = 30)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        assertFalse(flow.state.value.awaitsCode)
        flow.submit()
        assertTrue(flow.state.value.awaitsCode)
        assertEquals(30, flow.state.value.resendIn)
        assertFalse(flow.state.value.canResend)
        testScheduler.advanceTimeBy(10_500)
        assertEquals(20, flow.state.value.resendIn)
        flow.enterCode("123456")
        assertTrue(flow.state.value.canResend)

        // Every code of this flow is spent, so none "still works".
        auth.signUpAnswer = Response.error(429, problem("too_many_codes"))
        flow.resendCode()
        assertEquals(EmailSignIn.Message(R.string.email_signin_error_too_many_codes), flow.state.value.error)

        // A new one clears the old digits and starts the pause again.
        auth.signUpAnswer = Response.success(202, Unit)
        flow.resendCode()
        assertEquals("", flow.state.value.code)
        assertEquals(30, flow.state.value.resendIn)
        testScheduler.advanceTimeBy(30_500)
        assertTrue(flow.state.value.canResend)

        // After a quarter of an hour the server takes it no more.
        testScheduler.advanceTimeBy(15 * 60_000)
        auth.signUpAnswer = Response.error(429, problem("too_many_codes"))
        flow.resendCode()
        assertEquals(EmailSignIn.Message(R.string.email_signin_error_too_many_codes), flow.state.value.error)
    }

    @Test
    fun `the pause goes on while the app is away`() = runTest {
        var clock = 0L
        val flow = flow(Auth(), this, resendPause = 30, now = { clock })
        flow.show(EmailSignIn.Step.FORGOT)
        flow.onEmail("someone@example.com")
        flow.submit()
        assertEquals(30, flow.state.value.resendIn)

        // Half a minute in the mail app, where nothing ticks.
        clock = 30_000
        testScheduler.advanceTimeBy(1_500)
        assertEquals(0, flow.state.value.resendIn)
    }

    @Test
    fun `after three wrong codes none is said to work still`() = runTest {
        val auth = Auth()
        val flow = flow(auth, this)
        // Fresh answers each time: a body can be read only once.
        fun wrong(code: String) {
            auth.verifyAnswer = Response.error(400, problem("invalid_code"))
            flow.onCode(code)
            flow.submit()
            assertEquals(R.string.email_signin_error_invalid_code, flow.state.value.error?.text)
        }
        fun askAgain() {
            auth.signUpAnswer = Response.error(429, problem("too_many_codes"))
            flow.resendCode()
            assertEquals(R.string.email_signin_error_too_many_codes, flow.state.value.error?.text)
        }
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()
        wrong("111111")
        wrong("222222")
        askAgain()
        assertEquals(R.string.email_signin_code_still_works, flow.state.value.error?.more)

        // The third wrong one uses the codes up, though the server says so only at the fourth.
        wrong("333333")
        askAgain()
        assertEquals(null, flow.state.value.error?.more)
    }

    @Test
    fun `a wait given as a date is not read`() = runTest {
        val auth = Auth().apply { signUpAnswer = tooManyCodes(retryAfter = "Wed, 30 Dec 2026 10:00:00 GMT") }
        val flow = flow(auth, this)
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        flow.submit()

        assertEquals(EmailSignIn.Message(R.string.email_signin_error_too_many_codes), flow.state.value.error)
    }

    @Test
    fun `a wrong code after two mails points at the newest`() {
        val wrong = ApiResult.Failure.Unexpected(400, "invalid_code")
        assertEquals(null, EmailSignIn.message(wrong, codesAsked = 1).more)
        assertEquals(R.string.email_signin_newest_code, EmailSignIn.message(wrong, codesAsked = 2).more)
    }

    @Test
    fun `a sign-up goes on at the code after the process was ended`() = runTest {
        val handle = SavedStateHandle()
        val auth = Auth()
        val first = flow(auth, this, RFC_PROOF, resendPause = 30, saved = PendingEmailCode(handle))
        first.show(EmailSignIn.Step.SIGN_UP)
        first.onEmail(" someone@example.com ")
        first.onPassword("a long password")
        first.submit()
        first.onCode("123")
        // Neither the password nor the code is written down.
        handle.keys().forEach { key ->
            assertFalse(key, handle.get<Any>(key).toString().let { "a long password" in it || it == "123" })
        }

        val saved = PendingEmailCode(handle.restored())
        var finished = false
        val now = { testScheduler.currentTime + 10_000 }
        val second = flow(auth, this, resendPause = 30, now = now, saved = saved, waiting = saved.load(now())) { finished = true }
        val state = second.state.value
        assertEquals(EmailSignIn.Step.VERIFY, state.step)
        assertEquals("someone@example.com", state.email)
        assertTrue(state.asksPassword)
        assertEquals(20, state.resendIn)

        // The last digit does not send it: the password is still missing.
        second.enterCode("123456")
        assertFalse(second.state.value.canSubmit)
        second.onPassword("a long password")
        assertEquals(null, auth.verified)
        second.submit()
        assertTrue(finished)
        assertEquals(
            VerifyEmail(
                email = "someone@example.com",
                code = "123456",
                password = "a long password",
                verifier = RFC_PROOF.verifier,
            ),
            auth.verified,
        )
    }

    @Test
    fun `a sign-up that goes on asks for another code only with its password`() = runTest {
        val auth = Auth()
        val waiting = PendingEmailCode.Waiting(
            EmailSignIn.Step.VERIFY, "someone@example.com", RFC_PROOF.verifier, sentAt = 0, codesAsked = 1, wrongCodes = 0,
        )
        val flow = flow(auth, this, waiting = waiting)
        assertFalse(flow.state.value.canResend)
        flow.onPassword("a long password")
        flow.resendCode()
        assertEquals(
            listOf(PasswordSignUp(challenge = RFC_CHALLENGE, email = "someone@example.com", password = "a long password")),
            auth.signUps,
        )

        // Which of the two was wrong the server does not say.
        auth.verifyAnswer = Response.error(400, problem("invalid_code"))
        flow.onCode("123456")
        flow.submit()
        assertEquals(R.string.email_signin_error_code_or_password, flow.state.value.error?.text)
    }

    @Test
    fun `a reset goes on at its code and new password`() = runTest {
        val handle = SavedStateHandle()
        val auth = Auth()
        val first = flow(auth, this, RFC_PROOF, saved = PendingEmailCode(handle))
        first.show(EmailSignIn.Step.FORGOT)
        first.onEmail("someone@example.com")
        first.submit()

        val saved = PendingEmailCode(handle.restored())
        val second = flow(auth, this, saved = saved, waiting = saved.load(0))
        assertEquals(EmailSignIn.Step.RESET, second.state.value.step)
        assertFalse(second.state.value.asksPassword)
        second.onCode("123456")
        second.onPassword("a new password")
        second.submit()
        assertEquals(RFC_PROOF.verifier, auth.reset?.verifier)
    }

    @Test
    fun `nothing is kept of a code that ran out or whose tries are spent`() = runTest {
        val handle = SavedStateHandle()
        val auth = Auth()
        val flow = flow(auth, this, saved = PendingEmailCode(handle))
        flow.show(EmailSignIn.Step.SIGN_UP)
        flow.onEmail("someone@example.com")
        flow.onPassword("a long password")
        assertEquals(null, PendingEmailCode(handle.restored()).load(0))
        flow.submit()
        assertEquals(EmailSignIn.Step.VERIFY, PendingEmailCode(handle.restored()).load(1)?.step)
        assertEquals(null, PendingEmailCode(handle.restored()).load(EmailSignIn.CODE_LIFETIME_MS))

        // A time before the code was asked for: the phone was restarted.
        assertEquals(null, PendingEmailCode(handle.restored()).load(-1))

        fun wrongCode(flow: EmailSignIn) {
            auth.verifyAnswer = Response.error(400, problem("invalid_code"))
            flow.onCode("123456")
            flow.submit()
        }
        wrongCode(flow)
        wrongCode(flow)
        // The tries go on being counted where they were.
        val saved = PendingEmailCode(handle.restored())
        val resumed = flow(auth, this, saved = saved, waiting = saved.load(1))
        assertEquals(2, resumed.state.value.wrongCodes)
        resumed.onPassword("a long password")
        wrongCode(resumed)
        assertEquals(null, saved.load(1))
    }

    private companion object {
        /** The example of RFC 7636, appendix B. */
        val RFC_PROOF = DeviceProof("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        const val RFC_CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"

        fun session() = SessionResponse(
            accessToken = "access",
            tokenType = "Bearer",
            expiresIn = 900,
            refreshToken = "refresh",
            refreshTokenExpiresAt = OffsetDateTime.parse("2027-01-01T00:00:00Z"),
            newAccount = true,
        )

        fun tooManyCodes(retryAfter: String): Response<Unit> = Response.error(
            problem("too_many_codes"),
            okhttp3.Response.Builder()
                .request(okhttp3.Request.Builder().url("https://example.invalid/").build())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(429)
                .message("Too Many Requests")
                .header("Retry-After", retryAfter)
                .build(),
        )

        fun problem(code: String) =
            """{"status":401,"code":"$code"}""".toResponseBody("application/problem+json".toMediaType())
    }
}
