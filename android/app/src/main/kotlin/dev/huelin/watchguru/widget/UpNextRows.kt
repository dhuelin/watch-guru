package dev.huelin.watchguru.widget

/**
 * What the widget draws.
 *
 * Three states, not a nullable list: signed out is not the same as an empty
 * library, and neither is the same as "we could not reach anything". A widget
 * that renders all three as a blank rectangle is the most common way this
 * feature is got wrong -- see the acceptance criteria on #20, which ask for a
 * prompt when signed out rather than an error.
 */
sealed interface UpNextWidgetState {
    data object SignedOut : UpNextWidgetState
    data object Empty : UpNextWidgetState
    data class Unavailable(val offline: Boolean) : UpNextWidgetState
    data class Ready(val entries: List<UpNextWidgetEntry>) : UpNextWidgetState
}

/**
 * One row.
 *
 * A widget-shaped copy of the API model rather than the model itself: what the
 * widget needs is a handful of fields, and depending on the generated type here would
 * mean every regeneration of the client is a change to the widget's contract
 * with itself.
 */
data class UpNextWidgetEntry(
    val titleId: Long,
    val episodeId: Long,
    val title: String,
    val episodeCode: String,
    val episodeName: String?,
    val watchedEpisodes: Int,
    val airedEpisodes: Int,
    /** The series poster and the episode's still, as TMDB URLs (#281). */
    val posterUrl: String? = null,
    val stillUrl: String? = null,
) {
    /** Watched share of the aired episodes, 0 to 1. */
    val progress: Float
        get() = if (airedEpisodes > 0) (watchedEpisodes.toFloat() / airedEpisodes).coerceIn(0f, 1f) else 0f
}

/**
 * A mark made on the widget, for the few seconds its row speaks of it.
 *
 * @param place which row it was, so that it stays there while the series'
 *   next episode, or its absence, is already known
 * @param eventId the history entry the server made, which is what Undo
 *   deletes; null while there is none
 */
internal data class WidgetMark(
    val entry: UpNextWidgetEntry,
    val place: Int,
    val phase: Phase,
    val eventId: Long? = null,
) {
    /** The episode is not watched after all, and the button is back. */
    val mayBeMarked: Boolean get() = phase == Phase.REFUSED && eventId == null

    enum class Phase {
        /** On its way. Shown as watched already: the tap is the answer. */
        SENDING,

        /** Watched, or kept on the phone until there is a connection. */
        MARKED,

        /** Being taken back: the episode is next again. */
        UNDOING,

        /** The server would not take the mark, or its undo. */
        REFUSED,
    }
}

/** An entry as it is drawn, with the mark its row still speaks of. */
internal data class UpNextRow(val entry: UpNextWidgetEntry, val mark: WidgetMark? = null)

/**
 * The rows to draw: Up Next, with each fresh mark in the place it was made.
 *
 * The next episode is known before the mark has had its few seconds, and it
 * waits for them: a row that changed under the finger would hide what the
 * tap did, and with it the way back.
 */
internal fun upNextRows(entries: List<UpNextWidgetEntry>, marks: List<WidgetMark>): List<UpNextRow> {
    val rows = entries.map { entry ->
        val mark = marks.find { it.entry.titleId == entry.titleId }
        UpNextRow(mark?.entry ?: entry, mark)
    }.toMutableList()
    marks.filter { mark -> rows.none { it.mark === mark } }
        .sortedBy { it.place }
        .forEach { rows.add(it.place.coerceIn(0, rows.size), UpNextRow(it.entry, it)) }
    return rows
}
