package dev.huelin.watchguru.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ends the session on this phone when somebody signs out.
 *
 * The screen changes at once, but the session is needed a moment longer: the
 * backend forgets a phone only for the person it belongs to. Whoever signs in
 * during that moment waits for it to be over ([finished]); otherwise the end
 * of the last session would take theirs with it.
 *
 * No Android types, so it is testable on a plain JVM.
 */
class SessionEnd(
    private val tokens: TokenStore,
    private val devices: DeviceRegistrar,
    private val sessions: SessionRepository,
    private val clearLocalData: suspend () -> Unit,
    /** As long as the app: closing it right after the tap must not leave the session in place. */
    private val scope: CoroutineScope,
) {

    @Volatile
    private var ending: Job? = null

    /** Whether a session is still being ended: its tokens are there, and nobody is signed in. */
    val underWay: Boolean get() = ending?.isActive == true

    @Synchronized
    fun begin() {
        if (underWay) return
        tokens.signingOut = true
        val refreshToken = tokens.tokens()?.refreshToken
        // Before anything that can wait: nothing about this person is shown
        // from here on.
        devices.silence()
        ending = scope.launch {
            // Best-effort like the rest, as signing out must work on a plane,
            // and bounded, so a dead network cannot leave the session here.
            withTimeoutOrNull(UNREGISTER_TIMEOUT_MS) { devices.unregister() }
            tokens.clear()
            try {
                clearLocalData()
            } finally {
                tokens.signingOut = false
            }
            // Not waited for by the next sign-in. The refresh token expires
            // on its own if this never reaches the server.
            refreshToken?.let { scope.launch { sessions.logout(it) } }
        }
    }

    /**
     * Goes on with a sign-out that the app was closed in the middle of (#582).
     * Without this its session would still be there, and the next start
     * signed in again.
     *
     * @return whether there was one
     */
    @Synchronized
    fun finishIfCutOff(): Boolean {
        if (underWay || !tokens.signingOut) return false
        begin()
        return true
    }

    /** Returns once no session is being ended. Before a new one is saved. */
    suspend fun finished() {
        ending?.join()
    }

    private companion object {
        /** Long enough for one request, short enough not to strand a token. */
        const val UNREGISTER_TIMEOUT_MS = 5_000L
    }
}
