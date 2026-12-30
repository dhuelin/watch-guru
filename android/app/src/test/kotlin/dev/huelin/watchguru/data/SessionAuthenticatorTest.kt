package dev.huelin.watchguru.data

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Renewing a session on the server's 401.
 *
 * The concurrency test is the one that matters. Refresh tokens rotate, and the
 * backend treats a spent token presented again as theft and revokes the whole
 * session -- so two requests that 401 at the same moment must produce one
 * refresh, not two. Getting that wrong signs the user out precisely when the
 * app is busiest, which is also when it is hardest to reproduce.
 *
 * The other half (#406): only a refused refresh ends the session. One that
 * could not be made keeps it.
 */
class SessionAuthenticatorTest {

    private fun tokens(access: String, refresh: String = "refresh-1") =
        Tokens(access, refresh, Instant.now().plusSeconds(900))

    /** The time the authenticator reads (where a test hands it this clock) and the answers are stamped with. */
    private var clock = 1_000L

    private fun unauthorised(request: Request, prior: Response? = null, receivedAt: Long = clock): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(401)
            .message("Unauthorized")
            .body("".toResponseBody(null))
            .receivedResponseAtMillis(receivedAt)
            .apply { if (prior != null) priorResponse(prior) }
            .build()

    /** What the call failed as because its session could not be renewed, or null if it did not fail so. */
    private fun renewalFailure(call: () -> Request?): ApiResult.Failure? =
        try {
            call()
            null
        } catch (e: SessionRenewalUnavailable) {
            e.failure
        }

    private fun request(token: String?): Request =
        Request.Builder()
            .url("https://api.watch-guru.test/api/v1/me")
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()

    @Test
    fun `refreshes once and retries with the new token`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        val calls = AtomicInteger()
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = { presented ->
                calls.incrementAndGet()
                assertEquals("refresh-1", presented)
                Renewal.Renewed(tokens("new-access", "refresh-2"))
            },
            onSessionLost = { throw AssertionError("session should not be lost") },
        )

        val retry = authenticator.authenticate(null, unauthorised(request("old-access")))

        assertEquals("Bearer new-access", retry?.header("Authorization"))
        assertEquals(1, calls.get())
        // The rotated refresh token is what the next renewal must present.
        assertEquals("refresh-2", store.tokens()?.refreshToken)
    }

    @Test
    fun `gives up and signs out when the refresh token is refused`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        var lost = 0
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = { Renewal.Refused },
            onSessionLost = { lost++ },
        )

        val retry = authenticator.authenticate(null, unauthorised(request("old-access")))

        // Null hands the 401 back to the caller rather than looping.
        assertNull(retry)
        assertEquals(1, lost)
    }

    @Test
    fun `a renewal that could not be made keeps the session and fails the call as what stopped it`() {
        // #406: a timeout, a server error during a deploy, a rate limit or an
        // answer that cannot be read say nothing about the token. Signing out
        // here would sign out everyone who opens the app in that moment.
        val stoppedBy = listOf(
            ApiResult.Failure.Offline,
            ApiResult.Failure.Upstream,
            ApiResult.Failure.Unexpected(500, null),
            ApiResult.Failure.Unexpected(429, null),
            ApiResult.Failure.Unexpected(null, "unreadable"),
        )
        for (failure in stoppedBy) {
            val session = tokens("old-access")
            val store = InMemoryTokenStore(session)
            val authenticator = SessionAuthenticator(
                tokens = store,
                refresh = { Renewal.Unavailable(failure) },
                onSessionLost = { throw AssertionError("session should not be lost on $failure") },
            )

            val thrown = try {
                authenticator.authenticate(null, unauthorised(request("old-access")))
                null
            } catch (e: SessionRenewalUnavailable) {
                e
            }

            assertEquals(failure, thrown?.failure)
            // The call fails as what stopped the renewal, not as "offline" for
            // everything and not as a refused session.
            assertEquals(failure, failureOf(thrown!!))
            assertEquals(session, store.tokens())
        }
    }

    @Test
    fun `tries again on the next call after a renewal that could not be made`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        val answers = ArrayDeque<Renewal>(
            listOf(
                Renewal.Unavailable(ApiResult.Failure.Offline),
                Renewal.Renewed(tokens("new-access", "refresh-2")),
            ),
        )
        val presented = mutableListOf<String>()
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = { presented += it; answers.removeFirst() },
            onSessionLost = { throw AssertionError("session should not be lost") },
            now = { clock },
        )

        assertEquals(
            ApiResult.Failure.Offline,
            renewalFailure { authenticator.authenticate(null, unauthorised(request("old-access"))) },
        )
        // The next call: refused after that renewal had ended.
        clock += 1
        val retry = authenticator.authenticate(null, unauthorised(request("old-access")))

        assertEquals("Bearer new-access", retry?.header("Authorization"))
        // The same refresh token both times: the server answers a repeat
        // within its grace window, for the case where only the answer was lost.
        assertEquals(listOf("refresh-1", "refresh-1"), presented)
        assertEquals("refresh-2", store.tokens()?.refreshToken)
    }

    @Test
    fun `a renewal that got no answer keeps the session and fails the call as offline`() {
        val session = tokens("old-access")
        val store = InMemoryTokenStore(session)
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = { Renewal.Unanswered },
            onSessionLost = { throw AssertionError("session should not be lost") },
        )

        val failure = renewalFailure { authenticator.authenticate(null, unauthorised(request("old-access"))) }

        assertEquals(ApiResult.Failure.Offline, failure)
        assertEquals(session, store.tokens())
    }

    @Test
    fun `calls refused before a failed renewal ended share its outcome`() {
        // A screen's calls are refused together. With the server down, each
        // sending a refresh of its own, one after the other, would have the
        // last of them wait out every one of those before the screen can say
        // what is wrong.
        val store = InMemoryTokenStore(tokens("old-access"))
        val refreshes = AtomicInteger()
        val failure = ApiResult.Failure.Unexpected(503, null)
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = {
                refreshes.incrementAndGet()
                clock += 200 // the renewal takes a moment
                Renewal.Unavailable(failure)
            },
            onSessionLost = { throw AssertionError("session should not be lost") },
            now = { clock },
        )
        val first = unauthorised(request("old-access"))
        val refusedAlongside = unauthorised(request("old-access"))
        val refusedWhileItRan = unauthorised(request("old-access"), receivedAt = clock + 100)

        assertEquals(failure, renewalFailure { authenticator.authenticate(null, first) })
        assertEquals(failure, renewalFailure { authenticator.authenticate(null, refusedAlongside) })
        assertEquals(failure, renewalFailure { authenticator.authenticate(null, refusedWhileItRan) })
        assertEquals(1, refreshes.get())

        // A call refused after it ended is a new try.
        clock += 1
        assertEquals(failure, renewalFailure { authenticator.authenticate(null, unauthorised(request("old-access"))) })
        assertEquals(2, refreshes.get())
    }

    @Test
    fun `a failed renewal is shared only for a moment`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        val refreshes = AtomicInteger()
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = {
                refreshes.incrementAndGet()
                Renewal.Unavailable(ApiResult.Failure.Offline)
            },
            onSessionLost = { throw AssertionError("session should not be lost") },
            now = { clock },
        )
        val failedAt = clock
        renewalFailure { authenticator.authenticate(null, unauthorised(request("old-access"))) }

        // The device's clock was set back: every answer from now on is
        // stamped earlier than that failure, and none of them was waiting.
        clock = failedAt - 500
        renewalFailure { authenticator.authenticate(null, unauthorised(request("old-access"))) }
        assertEquals(2, refreshes.get())

        // Long after: an answer stamped before the failure, wherever it has
        // been, gets a try of its own.
        clock += 60_000
        renewalFailure { authenticator.authenticate(null, unauthorised(request("old-access"), receivedAt = 0)) }
        assertEquals(3, refreshes.get())
    }

    @Test
    fun `concurrent failures share one renewal that could not be made`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        val refreshes = AtomicInteger()
        val start = CountDownLatch(1)
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = {
                refreshes.incrementAndGet()
                Thread.sleep(50)
                Renewal.Unavailable(ApiResult.Failure.Offline)
            },
            onSessionLost = { throw AssertionError("session should not be lost") },
        )

        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        // Refused before any of them reaches the authenticator, as the calls
        // of one screen are.
        val refused = (1..threads).map { unauthorised(request("old-access"), receivedAt = System.currentTimeMillis()) }
        val results = refused.map { response ->
            pool.submit<ApiResult.Failure?> {
                start.await()
                renewalFailure { authenticator.authenticate(null, response) }
            }
        }
        start.countDown()
        val failures = results.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()

        assertEquals(1, refreshes.get())
        failures.forEach { assertEquals(ApiResult.Failure.Offline, it) }
        assertEquals("refresh-1", store.tokens()?.refreshToken)
    }

    @Test
    fun `a refusal does not end a session the user started while it was on its way`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = {
                // Signed out and in again during the renewal.
                store.save(tokens("other-access", "other-refresh"))
                Renewal.Refused
            },
            onSessionLost = { throw AssertionError("the new session must not be lost") },
        )

        assertNull(authenticator.authenticate(null, unauthorised(request("old-access"))))
        assertEquals("other-refresh", store.tokens()?.refreshToken)
    }

    @Test
    fun `an answer that arrives after signing out does not sign back in`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = {
                store.clear()
                Renewal.Renewed(tokens("new-access", "refresh-2"))
            },
            onSessionLost = { throw AssertionError("signing out is not a lost session") },
        )

        assertNull(authenticator.authenticate(null, unauthorised(request("old-access"))))
        assertNull(store.tokens())
    }

    @Test
    fun `does not retry a request that already carried a fresh token`() {
        // A retry that 401s too means the new token was rejected as well.
        // Refreshing again cannot help, and would loop.
        val store = InMemoryTokenStore(tokens("access"))
        val calls = AtomicInteger()
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = { calls.incrementAndGet(); Renewal.Renewed(tokens("another")) },
            onSessionLost = {},
        )

        val first = unauthorised(request("access"))
        val second = unauthorised(request("access"), prior = first)

        assertNull(authenticator.authenticate(null, second))
        assertEquals(0, calls.get())
    }

    @Test
    fun `does nothing when there is no session`() {
        val authenticator = SessionAuthenticator(
            tokens = InMemoryTokenStore(null),
            refresh = { throw AssertionError("must not refresh without a session") },
            onSessionLost = {},
        )

        assertNull(authenticator.authenticate(null, unauthorised(request(null))))
    }

    @Test
    fun `concurrent failures cause exactly one refresh`() {
        val store = InMemoryTokenStore(tokens("old-access"))
        val refreshes = AtomicInteger()
        val start = CountDownLatch(1)

        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = {
                refreshes.incrementAndGet()
                // Widen the window a real network call would occupy, so a
                // missing lock actually shows up rather than passing by luck.
                Thread.sleep(50)
                Renewal.Renewed(tokens("new-access", "refresh-2"))
            },
            onSessionLost = { throw AssertionError("session should not be lost") },
        )

        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val results = (1..threads).map {
            pool.submit<Request?> {
                start.await()
                authenticator.authenticate(null, unauthorised(request("old-access")))
            }
        }
        start.countDown()
        val retries = results.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()

        // One refresh, and every waiting request retried with its result.
        assertEquals(1, refreshes.get())
        retries.forEach { assertEquals("Bearer new-access", it?.header("Authorization")) }
    }

    @Test
    fun `a call of one account is not sent again as another`() {
        // Anna deletes her account, her session ends meanwhile and Ben signs
        // in. The refusal that comes then must not delete his (#682).
        fun tokenOf(account: String, issued: Int) = "e30." + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"$account","iat":$issued}""".toByteArray()) + ".c2ln"

        val store = InMemoryTokenStore(tokens(tokenOf("ben", 2)))
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = { throw AssertionError("nothing to renew") },
            onSessionLost = { throw AssertionError("Ben's session stays") },
        )

        assertNull(authenticator.authenticate(null, unauthorised(request(tokenOf("anna", 1)))))
        assertEquals(
            "Bearer ${tokenOf("ben", 2)}",
            authenticator.authenticate(null, unauthorised(request(tokenOf("ben", 1))))?.header("Authorization"),
        )
    }

    @Test
    fun `a request holding a stale token retries with the current one without refreshing`() {
        // This is the queued-request case: the session was already renewed
        // while this request was in flight, so spending another refresh token
        // would be both wasteful and, because they rotate, dangerous.
        val store = InMemoryTokenStore(tokens("current-access", "refresh-2"))
        val authenticator = SessionAuthenticator(
            tokens = store,
            refresh = { throw AssertionError("must not refresh; the store is already current") },
            onSessionLost = {},
        )

        val retry = authenticator.authenticate(null, unauthorised(request("stale-access")))

        assertEquals("Bearer current-access", retry?.header("Authorization"))
    }
}

/** [Tokens] expiry arithmetic, which decides when a refresh is even attempted. */
class TokensTest {

    @Test
    fun `expiry accounts for skew so a token is not used at the last moment`() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val session = Tokens("a", "r", now.plusSeconds(20))

        // Twenty seconds left, thirty seconds of skew: treat it as expired
        // rather than send a request that arrives after it dies.
        assertTrue(session.isExpired(now))
    }

    @Test
    fun `a token with plenty of life left is not expired`() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        assertTrue(!Tokens("a", "r", now.plusSeconds(900)).isExpired(now))
    }

    @Test
    fun `expiresIn is converted against the moment the response arrived`() {
        // Not against an absolute server timestamp: this device's clock may be
        // wrong, and the difference would be applied to every refresh.
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val session = tokensFrom("a", "r", expiresIn = 900, now = now)

        assertEquals(now.plusSeconds(900), session.accessTokenExpiresAt)
    }
}
