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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Exchanging a provider sign-in for a session, and ending one.
 *
 * Separate from [WatchGuruRepository] because it is the only part of the app
 * that talks to the API without a session, and because it must run on an HTTP
 * client that has no [SessionAuthenticator] installed -- otherwise a refusal
 * here triggers a refresh, which fails, which triggers a refresh.
 *
 * Contains no Android types, so it is testable on a plain JVM.
 */
class SessionRepository(
    private val auth: AuthenticationApi,
    private val io: CoroutineDispatcher,
    private val clock: () -> Instant = Instant::now,
    /** How long a refresh may take. Well inside the server's grace window, so a repeat still lands in it. */
    private val refreshTimeoutMs: Long = 15_000,
    /** How long after a refresh that got no answer it is repeated. */
    private val repeatAfterMs: Long = 1_500,
) {

    /**
     * Turns an Apple or Google ID token into a session.
     *
     * Also the account-creation call: the backend provisions a user the first
     * time it sees a valid token from a trusted issuer.
     *
     * @param nonce the raw nonce whose hash the token carries; see [SignInNonce].
     * @param authorizationCode Apple's, from the same sign-in. The backend needs it to end the
     *   sign-in at Apple should the account be deleted (#419).
     */
    suspend fun exchange(
        providerToken: String,
        nonce: String,
        authorizationCode: String? = null,
    ): ApiResult<SignedIn> = withContext(io) {
        var newAccount = false
        callForTokens {
            auth.createSession(
                ExchangeToken(nonce = nonce, providerToken = providerToken, authorizationCode = authorizationCode),
            ).also {
                newAccount = it.body()?.newAccount == true
            }
        }.map { SignedIn(it, newAccount) }
    }

    // Email and password (#213). A refusal carries the server's `code` as an
    // Unexpected failure's message, as the social routes do; the codes are in
    // docs/AUTHENTICATION.md.

    /**
     * Starts signing up: the server mails a code, and nothing else happens until [verifyEmail].
     *
     * @param proof ties the code to this app; the same one goes to [verifyEmail]
     */
    suspend fun signUp(email: String, password: String, proof: DeviceProof): ApiResult<Unit> = withContext(io) {
        refusable {
            auth.signUpWithPassword(PasswordSignUp(challenge = proof.challenge, email = email, password = password))
        }
    }

    /**
     * Finishes signing up with the mailed code. The password and the proof go along: the server
     * checks the code together with the password the sign-up was started with, and only for the
     * app that asked for it.
     */
    suspend fun verifyEmail(email: String, code: String, password: String, proof: DeviceProof): ApiResult<SignedIn> =
        withContext(io) {
            signedIn {
                auth.verifyEmail(
                    VerifyEmail(code = code, email = email, password = password, verifier = proof.verifier),
                )
            }
        }

    suspend fun signIn(email: String, password: String): ApiResult<SignedIn> = withContext(io) {
        signedIn { auth.signInWithPassword(PasswordCredentials(email = email, password = password)) }
    }

    /**
     * Mails a code for a new password, if the address has an account; the answer is the same either way.
     *
     * @param proof ties the code to this app; the same one goes to [resetPassword]
     */
    suspend fun requestPasswordReset(email: String, proof: DeviceProof): ApiResult<Unit> = withContext(io) {
        refusable { auth.requestPasswordReset(PasswordResetRequest(challenge = proof.challenge, email = email)) }
    }

    /** Sets a new password with the mailed code; every other session of the account ends. */
    suspend fun resetPassword(email: String, code: String, password: String, proof: DeviceProof): ApiResult<SignedIn> =
        withContext(io) {
            signedIn {
                auth.resetPassword(
                    PasswordReset(code = code, email = email, password = password, verifier = proof.verifier),
                )
            }
        }

    private suspend fun signedIn(block: suspend () -> retrofit2.Response<SessionResponse>): ApiResult<SignedIn> {
        var newAccount = false
        return when (val result = refusable { block().also { newAccount = it.body()?.newAccount == true } }) {
            is ApiResult.Success -> ApiResult.Success(SignedIn(tokens(result.value), newAccount))
            is ApiResult.Failure -> result
        }
    }

    private suspend fun <T> refusable(block: suspend () -> retrofit2.Response<T>): ApiResult<T> =
        try {
            val response = block()
            val code = if (response.isSuccessful) null else SocialRepository.problemCode(response.errorBody()?.string())
            if (code != null) {
                ApiResult.Failure.Unexpected(
                    response.code(),
                    code,
                    retryAfter = response.headers()["Retry-After"]?.trim()?.toLongOrNull()?.takeIf { it > 0 },
                )
            } else {
                apiCall { response }
            }
        } catch (e: java.io.IOException) {
            ApiResult.Failure.Offline
        } catch (e: Exception) {
            ApiResult.Failure.Unexpected(null, e.message)
        }

    /**
     * A new session, and whether this sign-in created the account: analytics
     * counts a sign-up then (docs/ANALYTICS.md). A backend that predates the
     * flag reports no new account.
     */
    data class SignedIn(val tokens: Tokens, val newAccount: Boolean)

    /**
     * Rotates a refresh token.
     *
     * A [Renewal] rather than an [ApiResult], because the caller,
     * [SessionAuthenticator], must tell apart what an [ApiResult] blurs: the
     * server refusing the token, which ends the session, and everything else,
     * which does not (#406).
     *
     * A refresh that may have arrived without its answer coming back
     * ([Renewal.Unanswered]) is repeated once, soon. The server answers such a
     * repeat only for a short while (its grace window), so waiting for the
     * user's next tap could be too late; that is also why the refresh gets
     * its own, shorter time limit.
     */
    suspend fun refresh(refreshToken: String): Renewal = withContext(io) {
        val first = refreshOnce(refreshToken)
        if (first != Renewal.Unanswered) return@withContext first
        delay(repeatAfterMs)
        refreshOnce(refreshToken)
    }

    private suspend fun refreshOnce(refreshToken: String): Renewal {
        var status: Int? = null
        var unanswered = false
        val result = callForTokens {
            try {
                val response = withTimeoutOrNull(refreshTimeoutMs) {
                    auth.refreshSession(RefreshSession(refreshToken))
                } ?: throw SocketTimeoutException("no answer to the refresh in time")
                response.also { status = it.code() }
            } catch (e: IOException) {
                unanswered = mayHaveArrived(e)
                throw e
            }
        }
        return when (result) {
            is ApiResult.Success -> Renewal.Renewed(result.value)
            is ApiResult.Failure -> when {
                // Only this is the server saying no to the token itself.
                status == 401 -> Renewal.Refused
                unanswered -> Renewal.Unanswered
                else -> Renewal.Unavailable(stoppedBy(status, result))
            }
        }
    }

    /**
     * Ends the session server-side.
     *
     * Best-effort by design: the local tokens are cleared whether or not this
     * succeeds, because a user who taps sign out on a plane must still be
     * signed out. The server-side token then expires on its own.
     */
    suspend fun logout(refreshToken: String) {
        withContext(io) {
            runCatching { auth.endSession(RefreshSession(refreshToken)) }
        }
    }

    /**
     * What a failed refresh is to the call that needed it.
     *
     * The refresh's own status goes no further unless it is a server error.
     * A caller reads a 4xx as the server's answer to *its* request: the
     * offline queue would drop a mark for good because the refresh, not the
     * mark, was answered 429. And never [ApiResult.Failure.Upstream]: that
     * sentence is about the catalogue, which a refresh does not touch.
     */
    private fun stoppedBy(status: Int?, result: ApiResult.Failure): ApiResult.Failure =
        if (result is ApiResult.Failure.Offline) {
            result
        } else if (status == null) {
            ApiResult.Failure.Unexpected(null, (result as? ApiResult.Failure.Unexpected)?.message)
        } else if (status >= 500) {
            ApiResult.Failure.Unexpected(status, null)
        } else {
            ApiResult.Failure.Unexpected(null, "session renewal answered $status")
        }

    /**
     * Whether a request that failed in transport may have reached the server.
     * Not when no connection was made at all: then there is nothing to repeat
     * for, and the screen should show its offline state without a wait.
     */
    private fun mayHaveArrived(e: IOException): Boolean = when (e) {
        is UnknownHostException, is ConnectException, is NoRouteToHostException,
        is SSLHandshakeException, is SSLPeerUnverifiedException -> false
        // A connection that was never made times out with "failed to connect"
        // or "connect timed out"; one that was made, with "timeout" or "Read
        // timed out". If the wording ever changes, this only repeats once more
        // than needed.
        is SocketTimeoutException -> e.message?.contains("connect", ignoreCase = true) != true
        else -> true
    }

    private suspend fun callForTokens(
        block: suspend () -> retrofit2.Response<SessionResponse>,
    ): ApiResult<Tokens> = apiCall(block).map(::tokens)

    private fun tokens(session: SessionResponse): Tokens = tokensFrom(
        accessToken = session.accessToken,
        refreshToken = session.refreshToken,
        // expiresIn rather than the absolute timestamp: this device's clock
        // may be wrong, and the server's is the one that decides.
        expiresIn = session.expiresIn,
        now = clock(),
    )
}
