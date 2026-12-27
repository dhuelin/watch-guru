package dev.huelin.watchguru.data.offline

import java.time.Duration
import java.time.Instant

/**
 * The marks the server took a moment ago (#412).
 *
 * The queue says which marks still wait. This says which ones have just
 * stopped waiting, because for a short while after a mark is accepted the app
 * can still be holding, or be about to receive, an Up Next list that was made
 * without it:
 *
 * - A list asked for before the mark was accepted may arrive after it. It
 *   names the episode as next, and nothing in the queue says otherwise any
 *   more. [without] takes such an episode out again.
 * - A card that is still on screen can be tapped. That tap is the same
 *   viewing, so it is sent under the same reference and the server answers
 *   with the viewing it already has ([viewingOf]).
 *
 * In memory only, and only for [KEPT_FOR]: longer than any request can take
 * to answer. After that every list the app can hold was asked for after the
 * mark, and a second mark of the episode is a rewatch, as it should be.
 */
class RecentMarks(private val clock: () -> Instant = Instant::now) {

    /** What names one viewing to the server. */
    data class Viewing(val clientRef: String, val watchedAt: Instant)

    private class Entry(
        val order: Long,
        val at: Instant,
        val watched: PendingMutation.Watched,
        val viewing: Viewing?,
    )

    private val lock = Any()
    private var order = 0L
    private val entries = ArrayList<Entry>()

    /**
     * A point to compare later marks with. Taken before a list is asked for,
     * and handed back to [without] when the list arrives.
     */
    fun moment(): Long = synchronized(lock) { order }

    /**
     * The server has taken a mark.
     *
     * @param viewing its reference and time, for a mark of one episode
     */
    fun accepted(watched: PendingMutation.Watched, viewing: Viewing? = null) = synchronized(lock) {
        prune()
        order += 1
        entries += Entry(order, clock(), watched, viewing)
    }

    /** The viewing this episode was marked as a moment ago, if it was. */
    fun viewingOf(episodeId: Long): Viewing? = synchronized(lock) {
        prune()
        entries.lastOrNull { it.watched.episodeId == episodeId }?.viewing
    }

    /**
     * The episode was unmarked, or its viewing taken back: the next mark of
     * it is a new viewing.
     */
    fun forget(episodeId: Long) = synchronized(lock) {
        entries.removeAll { it.watched.episodeId == episodeId }
    }

    /**
     * A list without the cards that a mark accepted since [moment] has dealt
     * with.
     *
     * @param titleId the series a card is for
     * @param episodeId the episode it offers
     */
    fun <T> without(moment: Long, cards: List<T>, titleId: (T) -> Long, episodeId: (T) -> Long): List<T> {
        val since = synchronized(lock) {
            prune()
            entries.filter { it.order > moment }.map { it.watched }
        }
        if (since.isEmpty()) return cards
        return cards.filterNot { card -> since.any { it.covers(titleId(card), episodeId(card)) } }
    }

    fun clear() = synchronized(lock) { entries.clear() }

    private fun prune() {
        val oldest = clock().minus(KEPT_FOR)
        entries.removeAll { it.at.isBefore(oldest) }
    }

    companion object {
        /**
         * How long a mark is remembered. A request gives up after half a
         * minute at most, so a list asked for before a mark was accepted has
         * arrived or failed well within this.
         */
        val KEPT_FOR: Duration = Duration.ofMinutes(2)
    }
}
