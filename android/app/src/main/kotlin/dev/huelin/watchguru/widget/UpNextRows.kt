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
 * @param eventId the history entry the server made, which is what Undo
 *   deletes; null while there is none
 */
internal data class WidgetMark(
    val entry: UpNextWidgetEntry,
    val phase: Phase,
    val eventId: Long? = null,
) {
    /** The episode is not watched after all, and its button is back. */
    val mayBeMarked: Boolean get() = phase == Phase.REFUSED

    enum class Phase {
        /** On its way. Shown as watched already: the tap is the answer. */
        SENDING,

        /** Watched, or kept on the phone until there is a connection. */
        MARKED,

        /** Being taken back: the episode is next again. */
        UNDOING,

        /** The server would not take the mark. */
        REFUSED,

        /** The undo did not work: the episode is watched as before. */
        STILL_WATCHED,

        /**
         * The row has just moved on to the next episode. Its check does
         * nothing for a moment: it has taken the place of Undo, and a finger
         * on its way there must not mark another episode.
         */
        MOVED_ON,
    }
}

/** An entry as it is drawn, with the mark its row still speaks of. */
internal data class UpNextRow(val entry: UpNextWidgetEntry, val mark: WidgetMark? = null)

/**
 * The rows to draw: Up Next, with the fresh marks in it.
 *
 * The next episode is known before the mark has had its few seconds, and it
 * waits for them: a row that changed under the finger would hide what the
 * tap did, and with it the way back.
 *
 * @param order the series as they stood when one was marked. The server puts
 *   the one watched last on top, and rows that changed places after a tap
 *   would put another series' button where Undo was. New series go last.
 */
internal fun upNextRows(
    entries: List<UpNextWidgetEntry>,
    marks: List<WidgetMark>,
    order: List<Long> = emptyList(),
): List<UpNextRow> {
    val rows = entries.map { entry ->
        val mark = marks.find { it.entry.titleId == entry.titleId }
        if (mark == null || mark.phase == WidgetMark.Phase.MOVED_ON) UpNextRow(entry, mark) else UpNextRow(mark.entry, mark)
    }
    val shown = rows.mapNotNull { it.mark }.toSet()
    // The last episode of a series: gone from the list, not yet from its row.
    val gone = marks
        .filter { it !in shown && it.phase != WidgetMark.Phase.MOVED_ON }
        .map { UpNextRow(it.entry, it) }
    val places = order.withIndex().associate { (place, titleId) -> titleId to place }
    return (rows + gone).sortedBy { places[it.entry.titleId] ?: Int.MAX_VALUE }
}
