package dev.huelin.watchguru.data.offline

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant

/**
 * The changes waiting to reach the server, in the order they were made.
 *
 * Persisted, because the case this exists for is a user who marks three
 * episodes on a train and then closes the app. Losing those is worse than
 * never having accepted them.
 *
 * Synchronised rather than lock-free: enqueue happens on whatever thread a
 * screen is on, drain happens on a background one, and the cost of a lock on an
 * operation this rare is not worth reasoning about.
 */
class MutationQueue(
    private val files: FileStore,
    private val json: Json,
) {

    private val lock = Any()

    /**
     * Appends a mutation and returns it with its assigned id.
     *
     * Collapsing happens here rather than at drain time so the queue never
     * grows unboundedly while offline: toggling one episode watched and
     * unwatched forty times leaves two entries, not forty.
     */
    fun enqueue(build: (Long) -> PendingMutation): PendingMutation = synchronized(lock) {
        val current = load()
        val built = build((current.maxOfOrNull { it.id } ?: 0L) + 1)

        // A later mutation on the same target supersedes the earlier one. This
        // is only safe because these operations are absolute, not relative:
        // "unmark episode 5" does not depend on what came before it. A
        // relative operation -- "increment", say -- could never be collapsed
        // this way.
        // An unmark also takes back what was said about the viewing.
        val earlier = current.filter {
            it.target == built.target ||
                (built is PendingMutation.UnmarkEpisode && it is PendingMutation.ReviewEpisode && it.episodeId == built.episodeId)
        }
        // A mark of an episode whose mark already waits is that same viewing
        // (#412): a card that still offered it, a second tap on the widget.
        // The one that waits stays as it is, with its reference and its time,
        // so the server files one viewing; and it stays where it is in the
        // order, since moved to the back it would be sent after changes the
        // user made after it. Decided here, under the queue's own lock, so
        // that no second mark can slip in between the look and the write.
        if (built is PendingMutation.MarkEpisodeWatched) {
            earlier.filterIsInstance<PendingMutation.MarkEpisodeWatched>().lastOrNull()
                ?.let { return@synchronized it }
        }
        // The same season, or the same "up to here", marked twice in a row is
        // one mark. With something in between (an episode unmarked again) the
        // later one goes behind: replacing the first, it would give every
        // episode its own later time (#696).
        if (built.marksRange) {
            current.maxByOrNull { it.id }?.takeIf { it.target == built.target }
                ?.let { return@synchronized it }
        }
        // An unmark that waits stays, and the mark goes behind it (#567): the
        // server may still hold a viewing from before, and a mark on its own
        // would be filed as a second one. An unmark takes back everything, so
        // it does replace whatever waits for its episode.
        val superseded = when {
            built.marksRange -> emptyList()
            built is PendingMutation.MarkEpisodeWatched -> earlier.filterNot { it is PendingMutation.UnmarkEpisode }
            else -> earlier
        }
        // The other exception (#412): a change to a library entry says only
        // what it changes, so a rating waiting in the queue is carried into
        // the status change that replaces it instead of being lost with it.
        // Newest first, so that what was said last is what is kept.
        val mutation = superseded.sortedByDescending { it.id }.fold(built) { later, before -> later.carrying(before) }
        save(current - superseded.toSet() + mutation)
        mutation
    }

    fun pending(): List<PendingMutation> = synchronized(lock) { load().sortedBy { it.id } }

    fun remove(id: Long) = synchronized(lock) {
        save(load().filterNot { it.id == id })
    }

    fun clear() = synchronized(lock) {
        files.delete(FILE)
        files.delete(ATTEMPTS_FILE)
        files.delete(LOST_FILE)
    }

    /**
     * Changes that were given up and that the user has not been told about
     * yet (#412).
     *
     * Kept on disk like the queue: the run that gives a change up may be one
     * nobody is watching (started by the widget, or cut short by the app
     * being closed), and a notice that only the next launch can show must
     * still be there at the next launch.
     */
    fun lost(): Int = synchronized(lock) { files.read(LOST_FILE)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0 }

    /** Adds to [lost] and returns the new count. */
    fun addLost(more: Int): Int = synchronized(lock) {
        val now = lost() + more.coerceAtLeast(0)
        if (now > 0) files.write(LOST_FILE, now.toString()) else files.delete(LOST_FILE)
        now
    }

    /** The user has been told. */
    fun lostShown() = synchronized(lock) { files.delete(LOST_FILE) }

    /**
     * Notes that the server failed on this change once more, and says how
     * often and since when.
     *
     * Kept beside the queue rather than in it: the queue's file is read by
     * every version of the app, and an older one must still find the list of
     * changes it knows. A file it has never heard of costs it nothing.
     */
    fun failed(id: Long, at: Instant): Attempts = synchronized(lock) {
        val all = attempts()
        val before = all.firstOrNull { it.id == id }
        val now = Attempts(
            id = id,
            // No use counting past what any rule asks about.
            count = ((before?.count ?: 0) + 1).coerceAtMost(Attempts.COUNTED_UP_TO),
            firstFailedAtEpochSecond = before?.firstFailedAtEpochSecond ?: at.epochSecond,
        )
        saveAttempts(all.filterNot { it.id == id } + now)
        now
    }

    /** How often the server has failed on this change, for tests and the engine. */
    fun attemptsOf(id: Long): Attempts? = synchronized(lock) { attempts().firstOrNull { it.id == id } }

    /**
     * @param count how many sync runs ended on a server failure for this change
     * @param firstFailedAtEpochSecond when the first of them was
     */
    @Serializable
    data class Attempts(val id: Long, val count: Int, val firstFailedAtEpochSecond: Long) {
        companion object {
            const val COUNTED_UP_TO = 1_000
        }
    }

    private fun attempts(): List<Attempts> {
        val raw = files.read(ATTEMPTS_FILE) ?: return emptyList()
        // Unreadable: start counting again. The changes themselves are in the
        // other file and are not touched.
        return runCatching { json.decodeFromString(ListSerializer(Attempts.serializer()), raw) }
            .getOrDefault(emptyList())
    }

    private fun saveAttempts(attempts: List<Attempts>) {
        if (attempts.isEmpty()) {
            files.delete(ATTEMPTS_FILE)
        } else {
            files.write(ATTEMPTS_FILE, json.encodeToString(ListSerializer(Attempts.serializer()), attempts))
        }
    }

    private fun load(): List<PendingMutation> {
        val raw = files.read(FILE) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(PendingMutation.serializer()), raw)
        }.getOrElse {
            // Unreadable means a queue written by a version of the app that
            // knew different mutation types. Dropping it loses work, which is
            // bad; retrying forever against a parser that cannot read it is
            // worse, and would wedge every future sync.
            files.delete(FILE)
            // Its counts go with it: ids start again at 1, and the next
            // change must not inherit the failures of one it never was.
            files.delete(ATTEMPTS_FILE)
            emptyList()
        }
    }

    private fun save(mutations: List<PendingMutation>) {
        if (mutations.isEmpty()) {
            files.delete(FILE)
        } else {
            files.write(FILE, json.encodeToString(ListSerializer(PendingMutation.serializer()), mutations))
        }
        // Ids start again at 1 once the queue has emptied, so a count must
        // never outlive its change: the next change with that id would
        // inherit it.
        val waiting = mutations.mapTo(HashSet()) { it.id }
        val counted = attempts()
        val kept = counted.filter { it.id in waiting }
        if (kept.size != counted.size) saveAttempts(kept)
    }

    private companion object {
        const val FILE = "pending-mutations.json"
        const val ATTEMPTS_FILE = "pending-attempts.json"
        const val LOST_FILE = "pending-lost.txt"
    }
}
