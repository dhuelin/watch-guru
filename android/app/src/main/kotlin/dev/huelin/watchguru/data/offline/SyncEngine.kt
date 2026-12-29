package dev.huelin.watchguru.data.offline

import dev.huelin.watchguru.data.ApiResult
import java.time.Duration
import java.time.Instant

/**
 * Sends queued changes to the server, oldest first.
 *
 * The rules it enforces are the whole point, and each of them is a bug if
 * inverted:
 *
 * - **In order, and stop at the first offline failure.** Skipping a stuck
 *   mutation to make progress on later ones would apply them out of order --
 *   an unmark landing before the mark it was meant to undo leaves the episode
 *   watched.
 * - **A rejection is permanent; drop it.** A 404 for an episode that no longer
 *   exists, or a 422, will not become a success on the tenth attempt. Keeping
 *   it would block every mutation behind it for ever.
 * - **A server error is transient; keep it.** 5xx and offline both mean try
 *   again later. So do 408, 425 and 429: the server did not say no to the
 *   change, it said not now. And so does a 409, which this server answers
 *   when the very same change is being filed at that moment (the request the
 *   app stopped waiting for, still at work): the next try finds it done.
 * - **But not for ever (#412).** A change the server has failed on for a day,
 *   over several tries, no longer holds up the ones behind it: they are tried,
 *   and when one of them is accepted the server evidently works, so the
 *   failure belongs to that one change and it is given up. While nothing gets
 *   through, nothing is given up: an outage costs no one their changes.
 * - **An answer the app cannot read is still an answer.** The server said yes
 *   and did the work; only this version of the app cannot decode what came
 *   back, and sending the change again would get the same reply every time.
 *
 * Plain Kotlin with the actual API calls injected, so all of that is testable
 * without a network or a device.
 */
class SyncEngine(
    private val queue: MutationQueue,
    private val clock: () -> Instant = Instant::now,
    private val send: suspend (PendingMutation) -> ApiResult<*>,
) {

    companion object {
        /** Request timeout, too early, too many requests: 4xx that mean "later", not "no". */
        private val NOT_NOW = setOf(408, 425, 429)

        /**
         * Conflict. From this server: two requests for the same change
         * arrived together and the other one is doing the work. Counted like
         * a server failure rather than as "not now", so that a conflict that
         * never clears cannot hold the queue for ever.
         */
        private const val BEING_FILED = 409

        /** How many runs must have ended on a server failure for one change... */
        const val STUCK_AFTER_TRIES = 5

        /** ...and for how long, before the changes behind it are tried. */
        val STUCK_AFTER: Duration = Duration.ofHours(24)
    }

    /**
     * Drains what it can.
     *
     * @return what happened, so a caller can decide whether to refresh the
     *   screen or say "still offline".
     */
    suspend fun sync(): Outcome {
        var sent = 0
        var dropped = 0
        var lost = 0
        // Changes the server keeps failing on, passed over in this run. They
        // are given up only once something behind them is accepted.
        val passedOver = mutableListOf<PendingMutation>()
        val tried = HashSet<Long>()

        // Again from the top while there is something new: a change queued
        // while this run was sending must not wait for the next foreground.
        while (true) {
            val batch = queue.pending().filterNot { it.id in tried }
            if (batch.isEmpty()) break

            for (mutation in batch) {
                tried += mutation.id
                when (answer(send(mutation))) {
                    Answer.ACCEPTED -> {
                        queue.remove(mutation.id)
                        sent++
                        // The server works, so what it kept failing on is not
                        // coming back.
                        passedOver.forEach { queue.remove(it.id) }
                        dropped += passedOver.size
                        lost += passedOver.size
                        passedOver.clear()
                    }

                    // Done, as far as anyone can tell. Not taken as proof
                    // that the server works, though: the one other way to get
                    // here is a request this app could not write, which says
                    // nothing about the server.
                    Answer.UNREADABLE -> {
                        queue.remove(mutation.id)
                        sent++
                    }

                    // What a 404 says is that the thing is gone. For an
                    // unmark or a removal that is the state the user asked
                    // for, and nothing is lost. For a mark or an add it is
                    // not: what they did was not recorded.
                    Answer.GONE -> {
                        queue.remove(mutation.id)
                        dropped++
                        if (mutation.missedWhenGone) lost++
                    }

                    Answer.REFUSED -> {
                        queue.remove(mutation.id)
                        dropped++
                        lost++
                    }

                    // Still no network. Everything after this one has to wait
                    // its turn, so stop rather than reorder.
                    Answer.OFFLINE -> return Outcome(sent, dropped, lost, stoppedOffline = true)

                    // The session died mid-sync. Nothing queued can succeed
                    // until the user signs in again, and burning through the
                    // queue collecting 401s would drop nothing and achieve
                    // nothing.
                    Answer.UNAUTHORISED -> return Outcome(sent, dropped, lost, stoppedUnauthorised = true)

                    Answer.NOT_NOW -> return Outcome(sent, dropped, lost, stoppedTransient = true)

                    // Transient until proven otherwise: the user's work is not
                    // thrown away on a server having a bad minute, or a bad
                    // afternoon.
                    Answer.FAILED -> if (stuck(mutation)) {
                        passedOver += mutation
                    } else {
                        return Outcome(sent, dropped, lost, stoppedTransient = true)
                    }
                }
            }
        }
        // Passed over, and nothing behind them got through: they wait, so the
        // run did not finish.
        return Outcome(sent, dropped, lost, stoppedTransient = passedOver.isNotEmpty())
    }

    /** What an answer means for the change it answers. */
    private enum class Answer { ACCEPTED, UNREADABLE, GONE, REFUSED, OFFLINE, UNAUTHORISED, NOT_NOW, FAILED }

    private fun answer(result: ApiResult<*>): Answer = when (result) {
        is ApiResult.Success -> Answer.ACCEPTED
        is ApiResult.Failure.Offline -> Answer.OFFLINE
        is ApiResult.Failure.Unauthorised -> Answer.UNAUTHORISED
        // The server understood and said no. Retrying cannot change that, and
        // keeping it blocks the queue.
        is ApiResult.Failure.NotFound -> Answer.GONE
        is ApiResult.Failure.Upstream -> Answer.FAILED
        is ApiResult.Failure.Unexpected -> {
            val status = result.status
            when {
                // The server did it; the app could not read the reply.
                result.unreadable -> Answer.UNREADABLE
                // No answer to this change at all: a session that could not
                // be renewed just then, or something that went wrong here.
                status == null -> Answer.FAILED
                status in NOT_NOW -> Answer.NOT_NOW
                // The same change is being filed right now: not a no.
                status == BEING_FILED -> Answer.FAILED
                status in 400..499 -> Answer.REFUSED
                // 5xx.
                else -> Answer.FAILED
            }
        }
    }

    /**
     * Notes one more failed run for this change, and says whether the changes
     * behind it may now be tried.
     */
    private fun stuck(mutation: PendingMutation): Boolean {
        val now = clock()
        val attempts = queue.failed(mutation.id, now)
        val since = Duration.between(Instant.ofEpochSecond(attempts.firstFailedAtEpochSecond), now)
        return attempts.count >= STUCK_AFTER_TRIES && since >= STUCK_AFTER
    }

    /**
     * @param sent mutations the server accepted
     * @param dropped mutations removed without the server accepting them:
     *   refused, or given up.
     * @param lost those of [dropped] the user should hear about: refused,
     *   given up after a day of server failures, or a mark or an add of
     *   something the server no longer knows. Something they did was
     *   discarded.
     */
    data class Outcome(
        val sent: Int,
        val dropped: Int,
        val lost: Int = 0,
        val stoppedOffline: Boolean = false,
        val stoppedUnauthorised: Boolean = false,
        val stoppedTransient: Boolean = false,
    ) {
        val finished: Boolean
            get() = !stoppedOffline && !stoppedUnauthorised && !stoppedTransient
    }
}
