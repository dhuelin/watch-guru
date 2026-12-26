package dev.huelin.watchguru.data

import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.time.Instant

/**
 * Renews the session when the API says the access token is no longer good.
 *
 * Access tokens last fifteen minutes; refresh tokens last thirty days and
 * rotate on every use. This is what makes a session survive longer than the
 * access token without ever prompting the user again.
 *
 * An OkHttp [Authenticator] rather than an interceptor that checks the clock:
 * the server decides when a token is dead, and a device with a wrong clock
 * would otherwise either refresh constantly or never.
 *
 * Only a refusal of the refresh token ends the session (#406). A renewal that
 * could not be made (no connection, a server error, an answer that cannot be
 * read) says nothing about the token: the session is kept and the call fails
 * as what stopped the renewal, so a deploy or a short outage does not sign out
 * everyone who opens the app in that moment.
 *
 * @param refresh exchanges a refresh token for a new session. A lambda rather
 *   than the generated API type so this class stays free of Retrofit and
 *   testable on a plain JVM -- it must be backed by an HTTP client that does
 *   *not* have this authenticator installed, or a failing refresh recurses.
 * @param onSessionLost called when the refresh token is no longer accepted.
 *   That is not a transient error: the token was revoked, expired, or the
 *   server detected it being reused. The user has to sign in again.
 */
class SessionAuthenticator(
    private val tokens: TokenStore,
    private val refresh: suspend (String) -> Renewal,
    private val onSessionLost: () -> Unit,
) : Authenticator {

    /**
     * @throws SessionRenewalUnavailable when the renewal could not be made.
     *   The call then fails with it, and [apiCall] reports what stopped the
     *   renewal instead of a refused session.
     */
    override fun authenticate(route: Route?, response: Response): Request? {
        // A retry that also came back 401 means the fresh token was rejected
        // too, and refreshing again will not change that. Returning null gives
        // the 401 to the caller instead of looping until OkHttp gives up.
        if (response.priorResponse != null) {
            return null
        }

        val attempted = response.request.header(HEADER)

        // Serialised because refresh tokens rotate: two concurrent refreshes
        // would spend the same token twice, and of the two answers only one
        // can go on -- the other ends the session at its next renewal.
        // Getting this wrong would log the user out precisely when the app is
        // busiest.
        synchronized(this) {
            val current = tokens.tokens() ?: return null

            // Another request refreshed while this one waited for the lock.
            // Retry with what it obtained rather than spending a second token.
            if (bearer(current.accessToken) != attempted) {
                return retryWith(response.request, current.accessToken)
            }

            return when (val renewal = runBlocking { refresh(current.refreshToken) }) {
                is Renewal.Renewed -> {
                    // Signed out, or in again, while the renewal was on its
                    // way: the answer must not put this session back.
                    if (!stillHolds(current)) return null
                    tokens.save(renewal.tokens)
                    retryWith(response.request, renewal.tokens.accessToken)
                }

                Renewal.Refused -> {
                    // Only the session that was refused is lost, not one the
                    // user started in the meantime.
                    if (stillHolds(current)) onSessionLost()
                    null
                }

                is Renewal.Unavailable -> throw SessionRenewalUnavailable(renewal.failure)
            }
        }
    }

    private fun stillHolds(presented: Tokens): Boolean =
        tokens.tokens()?.refreshToken == presented.refreshToken

    private fun retryWith(request: Request, accessToken: String): Request =
        request.newBuilder().header(HEADER, bearer(accessToken)).build()

    private companion object {
        const val HEADER = "Authorization"
        fun bearer(token: String) = "Bearer $token"
    }
}

/**
 * Turns the server's `expiresIn` into an absolute instant.
 *
 * Kept here rather than in the DTO so the arithmetic is done once, at the
 * moment the response arrives, when "now" is still meaningful.
 */
fun tokensFrom(accessToken: String, refreshToken: String, expiresIn: Long, now: Instant): Tokens =
    Tokens(accessToken, refreshToken, now.plusSeconds(expiresIn))

/** What a renewal of the session came to. */
sealed interface Renewal {

    data class Renewed(val tokens: Tokens) : Renewal

    /**
     * The server said no to the refresh token itself (a 401): revoked,
     * expired, or presented twice. The user has to sign in again.
     */
    data object Refused : Renewal

    /**
     * No answer about the token: no connection, a server error, an answer
     * that could not be read. The session stays, and the next call tries again.
     */
    data class Unavailable(val failure: ApiResult.Failure) : Renewal
}

/**
 * The call's access token ran out and the session could not be renewed just
 * now. An [IOException] because that is all OkHttp lets an authenticator
 * throw; [failureOf] turns it back into [failure], so the screen shows what
 * stopped the renewal (offline, a server error) and not a refused session.
 */
class SessionRenewalUnavailable(val failure: ApiResult.Failure) :
    IOException("The session could not be renewed: $failure")
