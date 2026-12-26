package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.apis.AuthenticationApi
import dev.huelin.watchguru.api.models.ExchangeToken
import dev.huelin.watchguru.api.models.PasswordCredentials
import dev.huelin.watchguru.api.models.PasswordReset
import dev.huelin.watchguru.api.models.PasswordResetRequest
import dev.huelin.watchguru.api.models.RefreshSession
import dev.huelin.watchguru.api.models.SessionResponse
import dev.huelin.watchguru.api.models.VerifyEmail
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.time.Instant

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
) {

    /**
     * Turns an Apple or Google ID token into a session.
     *
     * Also the account-creation call: the backend provisions a user the first
     * time it sees a valid token from a trusted issuer.
     *
     * @param nonce the raw nonce whose hash the token carries; see [SignInNonce].
     */
    suspend fun exchange(providerToken: String, nonce: String): ApiResult<SignedIn> = withContext(io) {
        var newAccount = false
        callForTokens {
            auth.createSession(ExchangeToken(nonce = nonce, providerToken = providerToken)).also {
                newAccount = it.body()?.newAccount == true
            }
        }.map { SignedIn(it, newAccount) }
    }

    // Email and password (#213). A refusal carries the server's `code` as an
    // Unexpected failure's message, as the social routes do; the codes are in
    // docs/AUTHENTICATION.md.

    /** Starts signing up: the server mails a code, and nothing else happens until [verifyEmail]. */
    suspend fun signUp(email: String, password: String): ApiResult<Unit> = withContext(io) {
        refusable { auth.signUpWithPassword(PasswordCredentials(email = email, password = password)) }
    }

    /**
     * Finishes signing up with the mailed code. The password goes along: the server checks the
     * code together with the password the sign-up was started with.
     */
    suspend fun verifyEmail(email: String, code: String, password: String): ApiResult<SignedIn> =
        withContext(io) {
            signedIn { auth.verifyEmail(VerifyEmail(code = code, email = email, password = password)) }
        }

    suspend fun signIn(email: String, password: String): ApiResult<SignedIn> = withContext(io) {
        signedIn { auth.signInWithPassword(PasswordCredentials(email = email, password = password)) }
    }

    /** Mails a code for a new password, if the address has an account; the answer is the same either way. */
    suspend fun requestPasswordReset(email: String): ApiResult<Unit> = withContext(io) {
        refusable { auth.requestPasswordReset(PasswordResetRequest(email = email)) }
    }

    /** Sets a new password with the mailed code; every other session of the account ends. */
    suspend fun resetPassword(email: String, code: String, password: String): ApiResult<SignedIn> =
        withContext(io) {
            signedIn { auth.resetPassword(PasswordReset(code = code, email = email, password = password)) }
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
            if (code != null) ApiResult.Failure.Unexpected(response.code(), code) else apiCall { response }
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
     * [SessionAuthenticator], must tell two things apart that an [ApiResult]
     * blurs: the server refusing the token, which ends the session, and
     * everything else, which does not (#406).
     *
     * Refused means a 401 and nothing else. A 403 or a 404 here would come
     * from something in between or a wrong address, not from the token being
     * judged, so they keep the session like any other unexpected answer.
     */
    suspend fun refresh(refreshToken: String): Renewal = withContext(io) {
        var status: Int? = null
        val result = callForTokens {
            auth.refreshSession(RefreshSession(refreshToken)).also { status = it.code() }
        }
        when (result) {
            is ApiResult.Success -> Renewal.Renewed(result.value)
            is ApiResult.Failure -> when {
                status == 401 -> Renewal.Refused
                result is ApiResult.Failure.Unauthorised || result is ApiResult.Failure.NotFound ->
                    Renewal.Unavailable(ApiResult.Failure.Unexpected(status, null))
                else -> Renewal.Unavailable(result)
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
