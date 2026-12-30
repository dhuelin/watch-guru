package dev.huelin.watchguru.widget

import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.OfflineRepository.Written
import dev.huelin.watchguru.data.UP_NEXT_LIMIT
import dev.huelin.watchguru.widget.WidgetMark.Phase
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Marking an episode on the Up Next widget, and taking it back (#417).
 *
 * The row answers with the tap, says for a few seconds what was marked and
 * offers Undo, then moves on to the next episode.
 *
 * [tick] and [undo] end with the server's answer to the change itself: they
 * run in a broadcast, Android waits for those one after the other, and the
 * next tap would wait for whatever else was done here. The list is read again
 * in [scope].
 *
 * No Android types, so it is tested on a plain JVM.
 *
 * @param mark sends the mark or keeps it for later, and names the history
 *   entry when the server made one
 * @param unmark deletes that entry again
 * @param redraw makes a widget that is not being kept up to date at the
 *   moment draw what is held here; never throws
 * @param saidForMs how long a row speaks of a mark
 * @param scope outlives the tap: what is under way is not cut off with it
 */
internal class WidgetTicks<A>(
    private val contents: WidgetContents<UpNextWidgetState, A>,
    private val mark: suspend (entry: Tapped, onSent: (Long) -> Unit) -> Written,
    private val unmark: suspend (eventId: Long, episodeId: Long) -> ApiResult<*>,
    private val redraw: suspend () -> Unit,
    private val saidForMs: () -> Long,
    private val scope: CoroutineScope,
) {

    /**
     * The episode a button was drawn for.
     *
     * @param order the series as they stood on the widget when it was drawn.
     *   It travels with the button: Android may have ended the app since, and
     *   with it all that was held here.
     */
    data class Tapped(val titleId: Long, val episodeId: Long, val order: List<Long> = emptyList())

    private val _marks = MutableStateFlow<List<WidgetMark>>(emptyList())

    /** The marks their rows still speak of; one for each series at most. */
    val marks: StateFlow<List<WidgetMark>> = _marks.asStateFlow()

    private val _order = MutableStateFlow<List<Long>>(emptyList())

    /** The series in the order they stood in when one was marked; empty for the server's. */
    val order: StateFlow<List<Long>> = _order.asStateFlow()

    /**
     * The button on a row.
     *
     * @return what became of it; null when nothing was sent, because this very
     *   mark is under way or the episode has been watched elsewhere since the
     *   row was drawn
     */
    suspend fun tick(tapped: Tapped): Written? {
        // Its row still says so, although the list behind it has moved on.
        if (_marks.value.any { it.entry.titleId == tapped.titleId && !it.mayBeMarked }) return null
        contents.showKept()
        if (contents.shown.value?.state == UpNextWidgetState.SignedOut) return null

        var current: WidgetMark? = null
        find(tapped)?.let {
            current = begin(it, tapped.order) ?: return null
            redraw()
        }
        if (seenElsewhere(tapped)) {
            current?.let { drop(it) }
            redraw()
            return null
        }
        // Nothing was kept on the phone, but there is an answer now.
        if (current == null) find(tapped)?.let {
            current = begin(it, tapped.order) ?: return null
            redraw()
        }

        var eventId: Long? = null
        val written = mark(tapped) { eventId = it }
        if (written is Written.Failed) {
            // The write reports itself when it is made. This one was not, and
            // the list that offered it may be why.
            contents.changed()
            follow(current, current?.copy(phase = Phase.REFUSED))
        } else {
            follow(current, current?.copy(phase = Phase.MARKED, eventId = eventId))
        }
        return written
    }

    /** Undo, while the row still offers it, or on one drawn a while ago. */
    suspend fun undo(tapped: Tapped, eventId: Long) {
        val marked = _marks.value.find { it.entry.episodeId == tapped.episodeId }
        val undoing = marked?.copy(phase = Phase.UNDOING, eventId = null)
        if (marked != null && undoing != null) {
            if (marked.eventId == null || !swap(marked, undoing)) return
            redraw()
        }
        // Gone already, from History or another phone, is what was asked for.
        when (unmark(eventId, tapped.episodeId)) {
            is ApiResult.Success, ApiResult.Failure.NotFound -> {
                contents.changed()
                scope.launch {
                    contents.catchUp()
                    // Only now: the list in hand does not offer it yet.
                    undoing?.let { drop(it) }
                    redraw()
                }
            }
            else -> follow(undoing, undoing?.copy(phase = Phase.STILL_WATCHED, eventId = eventId))
        }
    }

    /** The marks were another person's. */
    fun clear() {
        _marks.value = emptyList()
        _order.value = emptyList()
    }

    /** Nobody is in the middle of marking any more: the server's order again. */
    fun letGoOfOrder() {
        if (_marks.value.isEmpty()) _order.value = emptyList()
    }

    /**
     * The app is in front, so no finger is on the widget: the server's order
     * again, whatever a row still says.
     *
     * @return whether that changes anything, so that it has to be drawn
     */
    fun forgetOrder(): Boolean = _order.getAndUpdate { emptyList() }.isNotEmpty()

    /**
     * Whether the row was out of date: the list has moved on since the
     * launcher drew it, or is more than a few minutes old and, read again,
     * offers another episode. Plex, another phone or the iPad may have
     * recorded the episode since, and marking it once more would be a rewatch
     * nobody had (#417). Without an answer in time the tap counts as it
     * always did.
     */
    private suspend fun seenElsewhere(tapped: Tapped): Boolean {
        withTimeoutOrNull(CHECK_PATIENCE_MS) { contents.refreshIfOlder(TRUSTED_FOR) }
        if (!contents.isYounger(TRUSTED_FOR)) return false
        val entries = when (val state = contents.shown.value?.state) {
            is UpNextWidgetState.Ready -> state.entries
            UpNextWidgetState.Empty -> emptyList()
            else -> return false
        }
        val series = entries.find { it.titleId == tapped.titleId }
        // Missing from a full list it may just be further down.
            ?: return entries.size < UP_NEXT_READ
        return series.episodeId != tapped.episodeId
    }

    private fun entries(): List<UpNextWidgetEntry> =
        (contents.shown.value?.state as? UpNextWidgetState.Ready)?.entries.orEmpty()

    private fun find(tapped: Tapped): UpNextWidgetEntry? =
        entries().find { it.titleId == tapped.titleId && it.episodeId == tapped.episodeId }

    /**
     * Takes the row in one step, since two taps arrive on two threads; null
     * when the other one was first.
     */
    private fun begin(entry: UpNextWidgetEntry, order: List<Long>): WidgetMark? {
        val sending = WidgetMark(entry, Phase.SENDING)
        while (true) {
            val before = _marks.value
            val other = before.find { it.entry.titleId == entry.titleId }
            if (other != null && !other.mayBeMarked) return null
            val drawn = upNextRows(entries(), before, order.ifEmpty { _order.value }).map { it.entry.titleId }
            if (_marks.compareAndSet(before, before - listOfNotNull(other).toSet() + sending)) {
                _order.value = drawn
                return sending
            }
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

    /**
     * Says what became of a tap, at once, and moves the row on when it has
     * been said for long enough and the next episode is known: moving on
     * before that would offer the one just marked. A list that does not come
     * holds it up for a while only.
     *
     * @param from null when the tap had no row, so there is only the list to read
     */
    private suspend fun follow(from: WidgetMark?, to: WidgetMark?) {
        val said = from != null && to != null && swap(from, to)
        redraw()
        scope.launch {
            val reading = launch {
                contents.catchUp()
                redraw()
            }
            if (!said) return@launch
            delay(saidForMs())
            withTimeoutOrNull(LIST_PATIENCE_MS) { reading.join() }
            val movedOn = to.copy(phase = Phase.MOVED_ON, eventId = null)
            // Undone or marked again meanwhile: then that is what it says.
            if (!swap(to, movedOn)) return@launch
            redraw()
            delay(SETTLE_MS)
            drop(movedOn)
            redraw()
        }
    }

    internal companion object {
        /** How long a list is good enough to mark from without asking again. */
        val TRUSTED_FOR: Duration = Duration.ofMinutes(5)

        /** How long a tap waits for a newer list before it counts as it is. */
        const val CHECK_PATIENCE_MS = 4_000L

        /** How long a row waits for the next episode once it has had its say. */
        const val LIST_PATIENCE_MS = 20_000L

        /** How long a new button in Undo's place does nothing. */
        const val SETTLE_MS = 1_000L

        /**
         * How many series are asked for: more than are drawn, see
         * [seenElsewhere], and as many as the app asks for, since both keep
         * what they read in the same place.
         */
        const val UP_NEXT_READ = UP_NEXT_LIMIT
    }
}
