package dev.huelin.watchguru.data.offline

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A change the user made that the server has not accepted yet.
 *
 * Only changes worth surviving a restart are here. Reads are not queued -- a
 * search that failed offline is repeated by the user, not replayed behind their
 * back -- and neither is anything whose meaning depends on when it runs.
 *
 * Every one of these is safe to replay, which matters because the app cannot
 * tell "the server never saw it" from "the server saw it and the reply was
 * lost". Most are idempotent by nature -- unmarking an episode twice is
 * unmarking it. Logging a viewing is not: a second one is a *rewatch*, which is
 * a real thing people record. Those carry a `clientRef` instead, which the
 * server files the viewing under, so the replay of a send that did arrive
 * returns that same viewing rather than inventing a second one.
 *
 * The `@SerialName` of each is what a queue on somebody's phone calls it: the
 * class's full name on the day it was first written, before there was one. It
 * stays as it is when a class moves or is renamed; a queue with a name the app
 * does not know cannot be read and is thrown away.
 *
 * @param id monotonic, assigned on enqueue. Replay is strictly in this order:
 *   marking an episode and then unmarking it must not arrive the other way
 *   round, or the user's library ends up in a state they never asked for.
 */
@Serializable
sealed interface PendingMutation {

    val id: Long

    /** The thing this mutation acts on, used to collapse redundant work. */
    val target: String

    /**
     * Whether this marks several episodes at once. Such a mark only takes
     * what is still unwatched, so a second one adds to the first instead of
     * replacing it (#696).
     */
    val marksRange: Boolean get() = this is MarkWatchedUpTo || this is MarkSeasonWatched

    /**
     * This change, with whatever an earlier one on the same target said that
     * this one leaves alone.
     *
     * Only a change to a library entry has such parts (a status, a rating),
     * and the undo of a mark ([UnmarkEpisode]);
     * every other change says everything about its target and simply
     * replaces what waited.
     */
    fun carrying(earlier: PendingMutation): PendingMutation = this

    /**
     * What this change marks watched, if it marks anything (#412).
     *
     * Up Next leaves out a series while one of these waits, and for a moment
     * after it was sent: the list in hand was made without it, and tapping
     * the episode it still offers would be a second viewing.
     */
    val watched: Watched? get() = null

    /**
     * Whether "not found" means this change did not happen.
     *
     * For an unmark or a removal the thing being gone is what the user asked
     * for. For a mark or an add it means the server no longer knows the
     * episode or the title, and what the user did is not recorded anywhere.
     */
    val missedWhenGone: Boolean get() = false

    /**
     * @param titleId the series. Null only for a catch-up queued by a build
     *   that did not keep it.
     * @param episodeId the one episode marked; null for a mark that covers a
     *   range, where only the server knows which episodes it took.
     * @param upTo the episode a catch-up went up to, for one without a title.
     */
    data class Watched(val titleId: Long?, val episodeId: Long? = null, val upTo: Long? = null) {
        /** Whether a card of Up Next shows something this mark has dealt with. */
        fun covers(cardTitleId: Long, cardEpisodeId: Long): Boolean = when {
            episodeId != null -> cardEpisodeId == episodeId
            titleId != null -> cardTitleId == titleId
            else -> cardEpisodeId == upTo
        }
    }

    /**
     * @param watchedAtEpochSecond when the user actually watched it.
     *
     * Carried rather than recomputed on replay. Sending "now" when the train
     * reaches signal would file three episodes watched last night as watched
     * this morning, which is wrong on the history screen and wrong in the
     * streak calculation.
     *
     * @param clientRef names the viewing to the server, so a send whose reply
     *   was lost and the retry that follows it are one viewing rather than a
     *   viewing and a rewatch. Nullable only so that anything queued by an
     *   older build still deserializes; those replay as they used to.
     */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.MarkEpisodeWatched")
    data class MarkEpisodeWatched(
        override val id: Long,
        val episodeId: Long,
        val titleId: Long,
        val watchedAtEpochSecond: Long,
        val clientRef: String? = null,
    ) : PendingMutation {
        override val target: String get() = "episode:$episodeId"
        override val watched: Watched get() = Watched(titleId, episodeId)
        override val missedWhenGone: Boolean get() = true
    }

    /**
     * A film the user logged, possibly for a past date.
     *
     * Not collapsible with anything: two viewings of the same film are a film
     * and its rewatch, which is a thing people do and record on purpose. The
     * target is the reference rather than the title for exactly that reason.
     */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.LogFilmWatched")
    data class LogFilmWatched(
        override val id: Long,
        val titleId: Long,
        val watchedAtEpochSecond: Long,
        val clientRef: String,
    ) : PendingMutation {
        override val target: String get() = "film-viewing:$clientRef"
        override val missedWhenGone: Boolean get() = true
    }

    /**
     * @param undo true when this takes back a mark made by mistake: a sync may
     *   then still bring a viewing of the episode (#479). Defaulted so that
     *   anything queued by an older build still decodes.
     */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.UnmarkEpisode")
    data class UnmarkEpisode(
        override val id: Long,
        val episodeId: Long,
        val undo: Boolean = false,
    ) : PendingMutation {
        override val target: String get() = "episode:$episodeId"

        override fun carrying(earlier: PendingMutation): PendingMutation =
            // Behind an unmark that waits, an undo takes back the mark and
            // leaves the episode unwatched, as the user had said before.
            if (undo && earlier is UnmarkEpisode && !earlier.undo) copy(undo = false) else this
    }

    /**
     * What the user thought of an episode, from a log sheet that has closed
     * (#439). Says everything about the latest viewing, so a later one simply
     * replaces it.
     *
     * Not missed when gone: "not found" means the viewing it was about has
     * been taken back.
     *
     * @param mood the enum name
     */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.ReviewEpisode")
    data class ReviewEpisode(
        override val id: Long,
        val episodeId: Long,
        val rating: Int? = null,
        val mood: String? = null,
        val note: String? = null,
    ) : PendingMutation {
        override val target: String get() = "review:$episodeId"
    }

    /**
     * @param titleId the series, so Up Next can leave it out while this waits
     *   (#412). Nullable only so that a catch-up queued by an older build
     *   still deserializes.
     * @param watchedAtEpochSecond when the user marked it, as for a single
     *   episode. Null only for one queued by an older build, which goes out
     *   as it used to: dated when it arrives.
     */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.MarkWatchedUpTo")
    data class MarkWatchedUpTo(
        override val id: Long,
        val episodeId: Long,
        val titleId: Long? = null,
        val watchedAtEpochSecond: Long? = null,
    ) : PendingMutation {
        // Not collapsible against single-episode marks: it covers a range, and
        // treating it as the same target would drop marks it does not include.
        override val target: String get() = "up-to:$episodeId"
        override val watched: Watched get() = Watched(titleId, upTo = episodeId)
        override val missedWhenGone: Boolean get() = true
    }

    /** @param watchedAtEpochSecond as for [MarkWatchedUpTo] */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.MarkSeasonWatched")
    data class MarkSeasonWatched(
        override val id: Long,
        val titleId: Long,
        val seasonNumber: Int,
        val watchedAtEpochSecond: Long? = null,
    ) : PendingMutation {
        // Its own target for the same reason as MarkWatchedUpTo: it covers a
        // range, so it must never swallow or be swallowed by a single mark.
        override val target: String get() = "season:$titleId:$seasonNumber"
        override val watched: Watched get() = Watched(titleId)
        override val missedWhenGone: Boolean get() = true
    }

    /**
     * Adding a title the local catalogue may not have yet.
     *
     * Carries the *provider* id and type rather than our title id, because
     * that is what the endpoint takes: a title the user found in search may
     * not exist in our catalogue until this call imports it, so there is no
     * local id to store.
     *
     * @param status the enum name, or null to let the server choose its default
     */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.AddToLibrary")
    data class AddToLibrary(
        override val id: Long,
        val providerId: Long,
        val titleType: String,
        val status: String? = null,
    ) : PendingMutation {
        override val target: String get() = "library:$titleType:$providerId"
        override val missedWhenGone: Boolean get() = true
    }

    /**
     * @param status the enum name, or null to leave it alone
     * @param rating 0 to 10, or null to leave it alone. Carried because a
     *   rating queued offline is otherwise dropped on replay -- the mutation
     *   would be sent with only its status and quietly forget what the user
     *   actually typed.
     * @param clearRating true when the user took their rating back. Defaulted
     *   so that anything queued by an older build still decodes.
     */
    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.UpdateLibraryItem")
    data class UpdateLibraryItem(
        override val id: Long,
        val itemId: Long,
        val status: String? = null,
        val rating: Double? = null,
        val clearRating: Boolean? = null,
    ) : PendingMutation {
        override val target: String get() = "item:$itemId"

        /** On hold or dropped: Up Next leaves such a series out (#461). */
        val takesOffUpNext: Boolean get() = status == "ON_HOLD" || status == "DROPPED"

        override fun carrying(earlier: PendingMutation): PendingMutation {
            if (earlier !is UpdateLibraryItem) return this
            // A rating and taking a rating back are one answer to "what is the
            // rating": whichever this change says, or else what waited.
            val saysRating = rating != null || clearRating == true
            return copy(
                status = status ?: earlier.status,
                rating = if (saysRating) rating else earlier.rating,
                clearRating = if (saysRating) clearRating else earlier.clearRating,
            )
        }
    }

    @Serializable
    @SerialName("dev.huelin.watchguru.data.offline.PendingMutation.RemoveFromLibrary")
    data class RemoveFromLibrary(
        override val id: Long,
        val itemId: Long,
    ) : PendingMutation {
        override val target: String get() = "item:$itemId"
    }
}
