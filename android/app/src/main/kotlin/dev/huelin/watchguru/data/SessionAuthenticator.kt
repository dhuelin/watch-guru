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
    private val now: () -> Long = System::currentTimeMillis,
) : Authenticator {

    /**
     * The last renewal that could not be made: the token it presented, when it
     * ended, and what stopped it. Calls refused before it ended share its
     * outcome instead of each sending a refresh of their own, one after the
     * other, into the same outage. Guarded by the lock in [authenticate].
     */
    private var lastFailed: FailedRenewal? = null

    private class FailedRenewal(val refreshToken: String, val endedAtMillis: Long, val failure: ApiResult.Failure)

    /**
     * Whether [response] was refused while this renewal was still running, so
     * that its outcome is that call's too. Only for a moment afterwards: the
     * calls it is meant for were already waiting, and the bound keeps a clock
     * that was set back from handing an old failure to every new call.
     */
    private fun FailedRenewal.covers(refreshToken: String, response: Response): Boolean =
        this.refreshToken == refreshToken &&
            response.receivedResponseAtMillis <= endedAtMillis &&
            now() - endedAtMillis in 0..SHARED_FOR_MS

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
                // Only as the account that sent it (#682): a call of one person
                // that is refused after another signed in is over, or it would
                // change, or delete, something of theirs.
                if (attempted != null &&
                    Tokens.accountIdIn(attempted.removePrefix(bearer(""))) != current.accountId
                ) {
                    return null
                }
                return retryWith(response.request, current.accessToken)
            }

            // Refused together with a call whose renewal has just failed:
            // that outcome is this call's too. A call refused after it ended
            // tries afresh.
            lastFailed?.let { failed ->
                if (failed.covers(current.refreshToken, response)) {
                    throw SessionRenewalUnavailable(failed.failure)
                }
            }

            val renewal = runBlocking { refresh(current.refreshToken) }
            val stoppedBy = when (renewal) {
                is Renewal.Renewed -> null
                Renewal.Refused -> null
                // No answer came, so to the user it is the connection.
                Renewal.Unanswered -> ApiResult.Failure.Offline
                is Renewal.Unavailable -> renewal.failure
            }
            lastFailed = stoppedBy?.let { FailedRenewal(current.refreshToken, now(), it) }

            return when (renewal) {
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

                Renewal.Unanswered, is Renewal.Unavailable -> throw SessionRenewalUnavailable(stoppedBy!!)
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

        /** How long after a failed renewal the calls that waited for it still share its outcome. */
        const val SHARED_FOR_MS = 10_000L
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
     * The request may have reached the server, but no answer came back: a
     * timeout, a connection that dropped. The server may have rotated the
     * token all the same, which is why this one is repeated soon (the server
     * answers a repeat for a short while). The session stays.
     */
    data object Unanswered : Renewal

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
