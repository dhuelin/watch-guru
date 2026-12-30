package dev.huelin.watchguru.data

import dev.huelin.watchguru.data.offline.DataOwner
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Begins a session on this phone, however the person signed in.
 *
 * What the last one left behind is kept for the same account, whose changes
 * may still be waiting to be sent, and cleared for any other (#437, #497).
 */
class SessionStart(
    private val tokens: TokenStore,
    private val lastSession: SessionEnd,
    private val owner: DataOwner,
    private val clearLocalData: suspend () -> Unit,
    /** Clearing is disk work. */
    private val io: CoroutineDispatcher,
) {

    suspend fun begin(session: Tokens) {
        lastSession.finished()
        withContext(io) { owner.handOver(session.accountId, clearLocalData) }
        tokens.save(session)
    }

    /** At a start with a session from earlier: see [DataOwner.claim]. */
    fun resume() {
        // While one is being ended its tokens are still there, and its data
        // is going.
        if (!lastSession.underWay) owner.claim(tokens.tokens()?.accountId)
    }
}
