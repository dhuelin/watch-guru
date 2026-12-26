package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.AuthenticationApi
import dev.huelin.watchguru.api.models.ExchangeToken
import dev.huelin.watchguru.api.models.PasswordCredentials
import dev.huelin.watchguru.api.models.PasswordReset
import dev.huelin.watchguru.api.models.PasswordResetRequest
import dev.huelin.watchguru.api.models.RefreshSession
import dev.huelin.watchguru.api.models.SessionResponse
import dev.huelin.watchguru.api.models.VerifyEmail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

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
        override suspend fun signUpWithPassword(passwordCredentials: PasswordCredentials): Response<Unit> = notUsed()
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

    private fun repository(api: AuthenticationApi) =
        SessionRepository(api, Dispatchers.Unconfined, clock = { now })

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
    fun `no connection during the refresh is not a refusal`() = runTest {
        // #406: the request may even have arrived and only the answer was
        // lost. Either way nothing was said about the token.
        val repository = repository(StubAuth(onRefresh = { throw IOException("timeout") }))

        assertEquals(Renewal.Unavailable(ApiResult.Failure.Offline), repository.refresh("refresh-1"))
    }

    @Test
    fun `a server error or a busy server during the refresh is not a refusal`() = runTest {
        for (status in listOf(500, 502, 503, 429)) {
            val repository = repository(StubAuth(onRefresh = {
                Response.error(status, "".toResponseBody("application/json".toMediaType()))
            }))

            val failure = (repository.refresh("refresh-1") as Renewal.Unavailable).failure

            when (status) {
                // What the Fly proxy answers while the machine restarts.
                502, 503 -> assertEquals(ApiResult.Failure.Upstream, failure)
                else -> assertEquals(status, (failure as ApiResult.Failure.Unexpected).status)
            }
        }
    }

    @Test
    fun `only a 401 is a refusal, a 403 or a 404 keeps the session`() = runTest {
        // Neither is the server judging the token: a 403 comes from something
        // in between, a 404 from a wrong address.
        for (status in listOf(403, 404)) {
            val repository = repository(StubAuth(onRefresh = {
                Response.error(status, "".toResponseBody("application/json".toMediaType()))
            }))

            assertEquals(
                "status $status",
                Renewal.Unavailable(ApiResult.Failure.Unexpected(status, null)),
                repository.refresh("refresh-1"),
            )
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
