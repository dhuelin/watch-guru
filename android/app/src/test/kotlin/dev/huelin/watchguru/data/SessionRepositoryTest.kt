package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.AuthenticationApi
import dev.huelin.watchguru.api.models.ExchangeToken
import dev.huelin.watchguru.api.models.PasswordCredentials
import dev.huelin.watchguru.api.models.PasswordReset
import dev.huelin.watchguru.api.models.PasswordResetRequest
import dev.huelin.watchguru.api.models.PasswordSignUp
import dev.huelin.watchguru.api.models.RefreshSession
import dev.huelin.watchguru.api.models.SessionResponse
import dev.huelin.watchguru.api.models.VerifyEmail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.net.ssl.SSLHandshakeException

/**
 * Exchanging a provider sign-in for a session, and renewing one.
 *
 * The conversion of `expiresIn` is the part worth pinning: it is done against
 * the moment the response arrived, not against an absolute timestamp from the
 * server, because a device whose clock is wrong would otherwise apply that
 * error to every renewal for the life of the session.
 */
class SessionRepositoryTest {

    private val now = Instant.parse("2026-01-01T12:00:00Z")

    private class StubAuth(
        private val onCreate: suspend (ExchangeToken) -> Response<SessionResponse> = { notUsed() },
        private val onRefresh: suspend (RefreshSession) -> Response<SessionResponse> = { notUsed() },
        private val onEnd: suspend (RefreshSession) -> Response<Unit> = { notUsed() },
    ) : AuthenticationApi {
        override suspend fun createSession(exchangeToken: ExchangeToken) = onCreate(exchangeToken)
        override suspend fun refreshSession(refreshSession: RefreshSession) = onRefresh(refreshSession)
        override suspend fun endSession(refreshSession: RefreshSession) = onEnd(refreshSession)
        override suspend fun signUpWithPassword(passwordSignUp: PasswordSignUp): Response<Unit> = notUsed()
        override suspend fun verifyEmail(verifyEmail: VerifyEmail): Response<SessionResponse> = notUsed()
        override suspend fun signInWithPassword(passwordCredentials: PasswordCredentials): Response<SessionResponse> = notUsed()
        override suspend fun requestPasswordReset(passwordResetRequest: PasswordResetRequest): Response<Unit> = notUsed()
        override suspend fun resetPassword(passwordReset: PasswordReset): Response<SessionResponse> = notUsed()

        private companion object {
            fun notUsed(): Nothing = throw UnsupportedOperationException("not used in this test")
        }
    }

    private fun session(access: String, refresh: String, expiresIn: Long) = SessionResponse(
        accessToken = access,
        tokenType = "Bearer",
        expiresIn = expiresIn,
        refreshToken = refresh,
        refreshTokenExpiresAt = OffsetDateTime.ofInstant(
            Instant.parse("2026-01-31T12:00:00Z"), ZoneOffset.UTC,
        ),
    )

    // Short waits, so the repeat and the time limit of a refresh cost a test
    // milliseconds.
    private fun repository(api: AuthenticationApi) =
        SessionRepository(api, Dispatchers.Unconfined, clock = { now }, refreshTimeoutMs = 200, repeatAfterMs = 1)

    @Test
    fun `exchange returns tokens with expiry measured from receipt`() = runTest {
        var sent: String? = null
        var sentNonce: String? = null
        val repository = repository(StubAuth(onCreate = {
            sent = it.providerToken
            sentNonce = it.nonce
            Response.success(session("access-1", "refresh-1", expiresIn = 900))
        }))

        val result = repository.exchange("google-id-token", "the-raw-nonce-value")

        assertEquals("google-id-token", sent)
        assertEquals("the-raw-nonce-value", sentNonce)
        assertTrue(result is ApiResult.Success)
        val tokens = (result as ApiResult.Success).value.tokens
        assertEquals("access-1", tokens.accessToken)
        assertEquals("refresh-1", tokens.refreshToken)
        assertEquals(now.plusSeconds(900), tokens.accessTokenExpiresAt)
    }

    @Test
    fun `Apple's code goes along with its token, and Google's sign-in sends none`() = runTest {
        val sent = mutableListOf<String?>()
        val repository = repository(StubAuth(onCreate = {
            sent += it.authorizationCode
            Response.success(session("access-1", "refresh-1", expiresIn = 900))
        }))

        repository.exchange("apple-id-token", "the-raw-nonce-value", "c0de.0.x")
        repository.exchange("google-id-token", "the-raw-nonce-value")

        assertEquals(listOf("c0de.0.x", null), sent)
    }

    @Test
    fun `a rejected provider token is a failure, not a crash`() = runTest {
        // The realistic cause is a configuration mismatch: the app was built
        // with a client id the backend's audience list does not contain.
        val repository = repository(StubAuth(onCreate = {
            Response.error(401, "".toResponseBody("application/json".toMediaType()))
        }))

        assertTrue(repository.exchange("token", "nonce-nonce-nonce") is ApiResult.Failure.Unauthorised)
    }

    @Test
    fun `being offline during exchange is reported as offline`() = runTest {
        val repository = repository(StubAuth(onCreate = { throw IOException("no route to host") }))

        assertTrue(repository.exchange("token", "nonce-nonce-nonce") is ApiResult.Failure.Offline)
    }

    @Test
    fun `refresh presents the stored token and returns the rotated pair`() = runTest {
        var presented: String? = null
        val repository = repository(StubAuth(onRefresh = {
            presented = it.refreshToken
            Response.success(session("access-2", "refresh-2", expiresIn = 900))
        }))

        val renewal = repository.refresh("refresh-1")

        assertEquals("refresh-1", presented)
        val tokens = (renewal as Renewal.Renewed).tokens
        assertEquals("access-2", tokens.accessToken)
        // The rotated token, not the one presented: storing the old one would
        // spend it twice on the next renewal, which the server reads as theft.
        assertEquals("refresh-2", tokens.refreshToken)
    }

    @Test
    fun `a 401 from the refresh is the refusal that ends the session`() = runTest {
        val repository = repository(StubAuth(onRefresh = {
            Response.error(401, "".toResponseBody("application/json".toMediaType()))
        }))

        assertEquals(Renewal.Refused, repository.refresh("revoked"))
    }

    @Test
    fun `a refresh that got no answer is repeated once with the same token`() = runTest {
        // #406: the request may have arrived and only the answer been lost.
        // The server answers a repeat for a short while, so it is made now
        // and not left to the user's next tap.
        val presented = mutableListOf<String>()
        val repository = repository(StubAuth(onRefresh = {
            presented += it.refreshToken
            if (presented.size == 1) throw IOException("unexpected end of stream")
            Response.success(session("access-2", "refresh-2", expiresIn = 900))
        }))

        val renewal = repository.refresh("refresh-1")

        assertEquals("refresh-2", (renewal as Renewal.Renewed).tokens.refreshToken)
        assertEquals(listOf("refresh-1", "refresh-1"), presented)
    }

    @Test
    fun `a refresh that still gets no answer is not a refusal and is not repeated for ever`() = runTest {
        var calls = 0
        val repository = repository(StubAuth(onRefresh = {
            calls++
            throw SocketTimeoutException("timeout")
        }))

        assertEquals(Renewal.Unanswered, repository.refresh("refresh-1"))
        assertEquals(2, calls)
    }

    @Test
    fun `a refresh that takes too long is given up, so its repeat is still in time`() = runTest {
        var calls = 0
        val repository = repository(StubAuth(onRefresh = {
            calls++
            delay(5_000)
            Response.success(session("access-2", "refresh-2", expiresIn = 900))
        }))

        assertEquals(Renewal.Unanswered, repository.refresh("refresh-1"))
        assertEquals(2, calls)
    }

    @Test
    fun `a connection that was never made is offline and is not repeated`() = runTest {
        // Nothing reached the server, so there is no lost answer to ask for
        // again, and the screen should show its offline state without a wait.
        val neverConnected = listOf(
            UnknownHostException("api.watch-guru.test"),
            ConnectException("Failed to connect to api.watch-guru.test/203.0.113.1:443"),
            SocketTimeoutException("failed to connect to /203.0.113.1 (port 443) after 10000ms"),
            SocketTimeoutException("Connect timed out"),
            SSLHandshakeException("Chain validation failed"),
        )
        for (failure in neverConnected) {
            var calls = 0
            val repository = repository(StubAuth(onRefresh = {
                calls++
                throw failure
            }))

            assertEquals("$failure", Renewal.Unavailable(ApiResult.Failure.Offline), repository.refresh("refresh-1"))
            assertEquals("$failure", 1, calls)
        }
    }

    @Test
    fun `a server error during the refresh is not a refusal`() = runTest {
        // 502 and 503 are what the proxy answers while the server restarts.
        // Not "the catalogue is unavailable": a refresh does not touch it.
        for (status in listOf(500, 502, 503, 504)) {
            var calls = 0
            val repository = repository(StubAuth(onRefresh = {
                calls++
                Response.error(status, "".toResponseBody("application/json".toMediaType()))
            }))

            val failure = (repository.refresh("refresh-1") as Renewal.Unavailable).failure

            assertEquals("status $status", ApiResult.Failure.Unexpected(status, null), failure)
            // An answer came, so there is nothing to repeat for.
            assertEquals("status $status", 1, calls)
        }
    }

    @Test
    fun `only a 401 is a refusal, and the refresh's own 4xx never reaches the call`() = runTest {
        // A 403 comes from something in between, a 404 from a wrong address, a
        // 429 from a busy minute: none is the server judging the token. And
        // none is the server's answer to the call that needed the renewal, so
        // the status stays here. Passed on, a queued mark would be dropped for
        // good because the refresh, not the mark, was answered 429.
        for (status in listOf(400, 403, 404, 408, 429)) {
            val repository = repository(StubAuth(onRefresh = {
                Response.error(status, "".toResponseBody("application/json".toMediaType()))
            }))

            val failure = (repository.refresh("refresh-1") as Renewal.Unavailable).failure

            assertNull("status $status", (failure as ApiResult.Failure.Unexpected).status)
        }
    }

    @Test
    fun `logout does not throw when the server cannot be reached`() = runTest {
        // Sign-out has already cleared the local tokens by this point. A user
        // who taps sign out on a plane must still end up signed out.
        val repository = repository(StubAuth(onEnd = { throw IOException("offline") }))

        repository.logout("refresh-1")
    }
}
