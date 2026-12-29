package dev.huelin.watchguru.widget

import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.OfflineRepository.Written
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Marking an episode on the Up Next widget, and taking it back (#417).
 *
 * The row answers with the tap, says for a few seconds what was marked and
 * offers Undo, then moves on to the next episode.
 *
 * No Android types, so it is tested on a plain JVM.
 *
 * @param mark sends the mark or keeps it for later, and names the history
 *   entry when the server made one
 * @param unmark deletes that entry again
 * @param redraw makes a widget that is not being kept up to date at the
 *   moment draw what is held here
 * @param scope outlives the tap: what is under way is not cut off with it
 */
internal class WidgetTicks<A>(
    private val contents: WidgetContents<UpNextWidgetState, A>,
    private val mark: suspend (entry: Tapped, onSent: (Long) -> Unit) -> Written,
    private val unmark: suspend (eventId: Long, episodeId: Long) -> ApiResult<*>,
    private val redraw: suspend () -> Unit,
    private val scope: CoroutineScope,
) {

    /** The episode a button was drawn for. */
    data class Tapped(val titleId: Long, val episodeId: Long)

    private val _marks = MutableStateFlow<List<WidgetMark>>(emptyList())

    /** The marks their rows still speak of; one for each series at most. */
    val marks: StateFlow<List<WidgetMark>> = _marks.asStateFlow()

    /**
     * The button on a row.
     *
     * @return what became of it; null when nothing was sent, because this very
     *   mark is under way or the episode has been watched elsewhere since the
     *   row was drawn
     */
    suspend fun tick(tapped: Tapped): Written? {
        // Its row still says so, although the list behind it has moved on.
        if (_marks.value.any { it.entry.episodeId == tapped.episodeId && !it.mayBeMarked }) return null
        val drawn = entries()
        val place = drawn.indexOfFirst { it.episodeId == tapped.episodeId }
        var current: WidgetMark? = null
        if (place >= 0) {
            val sending = WidgetMark(drawn[place], place, WidgetMark.Phase.SENDING)
            // Taken in one step: two taps arrive on two threads.
            if (!begin(sending)) return null
            current = sending
            redraw()
        }

        if (seenElsewhere(tapped)) {
            current?.let { drop(it) }
            redraw()
            return null
        }

        var eventId: Long? = null
        val written = mark(tapped) { eventId = it }
        current?.let {
            val phase = if (written is Written.Failed) WidgetMark.Phase.REFUSED else WidgetMark.Phase.MARKED
            say(it, it.copy(phase = phase, eventId = eventId))
        }
        contents.refresh()
        redraw()
        return written
    }

    /** Undo, while the row still offers it, or on one drawn a while ago. */
    suspend fun undo(tapped: Tapped, eventId: Long) {
        val marked = _marks.value.find { it.entry.episodeId == tapped.episodeId }
        val undoing = marked?.copy(phase = WidgetMark.Phase.UNDOING, eventId = null)
        if (marked != null && undoing != null) {
            if (marked.eventId == null || !swap(marked, undoing)) return
            redraw()
        }
        val result = unmark(eventId, tapped.episodeId)
        contents.refresh()
        when {
            undoing == null -> Unit
            result is ApiResult.Success -> drop(undoing)
            // Still watched, then, and Undo is still what the row is for.
            else -> say(undoing, undoing.copy(phase = WidgetMark.Phase.REFUSED, eventId = eventId))
        }
        redraw()
    }

    /** The marks were another person's. */
    fun clear() {
        _marks.value = emptyList()
    }

    /**
     * Whether the row was out of date: the list has moved on since the
     * launcher drew it, or is more than a few minutes old and, read again,
     * no longer offers the episode. Plex, another phone or the
     * iPad may have recorded the episode since, and marking it once more would
     * be a rewatch nobody had (#417). Without an answer in time the tap counts
     * as it always did.
     */
    private suspend fun seenElsewhere(tapped: Tapped): Boolean {
        withTimeoutOrNull(CHECK_PATIENCE_MS) { contents.refreshIfOlder(TRUSTED_FOR) }
        if (!contents.isYounger(TRUSTED_FOR)) return false
        return when (contents.shown.value?.state) {
            is UpNextWidgetState.Ready, UpNextWidgetState.Empty ->
                entries().none { it.episodeId == tapped.episodeId }
            else -> false
        }
    }

    private fun entries(): List<UpNextWidgetEntry> =
        (contents.shown.value?.state as? UpNextWidgetState.Ready)?.entries.orEmpty()

    /** False when this episode's mark is being made, or was a moment ago. */
    private fun begin(sending: WidgetMark): Boolean {
        while (true) {
            val before = _marks.value
            val other = before.find { it.entry.titleId == sending.entry.titleId }
            if (other?.entry?.episodeId == sending.entry.episodeId && !other.mayBeMarked) return false
            if (_marks.compareAndSet(before, before - listOfNotNull(other).toSet() + sending)) return true
        }
    }

    private fun swap(from: WidgetMark, to: WidgetMark): Boolean {
        while (true) {
            val before = _marks.value
            if (from !in before) return false
            if (_marks.compareAndSet(before, before.map { if (it == from) to else it })) return true
        }
    }

    private fun drop(mark: WidgetMark) = _marks.update { it - mark }

    /** Shows an outcome for a while, then lets the row move on. */
    private fun say(from: WidgetMark, to: WidgetMark) {
        if (!swap(from, to)) return
        scope.launch {
            delay(SAID_FOR_MS)
            if (to in _marks.value) {
                drop(to)
                redraw()
            }
        }
    }

    internal companion object {
        /** How long a list is good enough to mark from without asking again. */
        val TRUSTED_FOR: Duration = Duration.ofMinutes(5)

        /** How long a tap waits for a newer list before it counts as it is. */
        const val CHECK_PATIENCE_MS = 4_000L

        /**
         * How long a row speaks of a mark. Short, because the next episode
         * waits behind it and somebody catching up wants that one; History
         * takes a mark back at any time.
         */
        const val SAID_FOR_MS = 5_000L
    }
}
