package dev.huelin.watchguru.widget

import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.OfflineRepository.Written
import dev.huelin.watchguru.widget.WidgetMark.Phase
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Marking on the Up Next widget, and taking it back (#417). */
@OptIn(ExperimentalCoroutinesApi::class)
class WidgetTicksTest {

    private var now = Instant.parse("2026-12-29T18:00:00Z")

    /** The server's list: the next episode of each series. */
    private var server = listOf(entry(1, 11), entry(2, 21))
    private var reachable = true
    private val marked = mutableListOf<Long>()
    private val undone = mutableListOf<Long>()
    private var answer: suspend (WidgetTicks.Tapped, (Long) -> Unit) -> Written = { tapped, onSent ->
        marked += tapped.episodeId
        server = server.map { if (it.episodeId == tapped.episodeId) entry(it.titleId, it.episodeId + 1) else it }
        onSent(900 + tapped.episodeId)
        Written.Sent
    }
    private var undoAnswer: ApiResult<*> = ApiResult.Success(Unit)

    private class Widget(val contents: WidgetContents<UpNextWidgetState, Unit>, val ticks: WidgetTicks<Unit>) {
        /** Episode and phase of each row, as drawn now. */
        fun rows() = upNextRows(
            (contents.shown.value?.state as? UpNextWidgetState.Ready)?.entries.orEmpty(), ticks.marks.value,
        ).map { it.entry.episodeId to it.mark?.phase }
    }

    private fun TestScope.widget(): Widget {
        val contents = WidgetContents<UpNextWidgetState, Unit>(
            signedOut = UpNextWidgetState.SignedOut,
            bare = Unit,
            read = {
                if (server.isEmpty()) WidgetReading(UpNextWidgetState.Empty, reachable)
                else WidgetReading(UpNextWidgetState.Ready(server), reachable)
            },
            held = { _, _ -> },
            fetch = { _, _ -> },
            clock = { now },
        )
        return Widget(
            contents,
            WidgetTicks(
                contents = contents,
                mark = { tapped, onSent -> answer(tapped, onSent) },
                unmark = { eventId, _ -> undone += eventId; undoAnswer },
                redraw = {},
                scope = backgroundScope,
            ),
        )
    }

    private fun tap(titleId: Long, episodeId: Long) = WidgetTicks.Tapped(titleId, episodeId)

    @Test
    fun `the row answers with the tap, says what was marked, then moves on`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        val sent = CompletableDeferred<Unit>()
        val send = answer
        answer = { tapped, onSent -> sent.await(); send(tapped, onSent) }

        val tick = launch { widget.ticks.tick(tap(1, 11)) }
        runCurrent()
        assertEquals(listOf(11L to Phase.SENDING, 21L to null), widget.rows())

        sent.complete(Unit)
        tick.join()
        assertEquals(listOf(11L to Phase.MARKED, 21L to null), widget.rows())
        assertEquals(911L, widget.ticks.marks.value.single().eventId)

        advanceTimeBy(WidgetTicks.SAID_FOR_MS + 1)
        assertEquals(listOf(12L to null, 21L to null), widget.rows())
    }

    @Test
    fun `episode after episode, each tap marks the one on show`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        repeat(3) {
            val (episode, phase) = widget.rows().first()
            assertNull(phase)
            widget.ticks.tick(tap(1, episode))
            advanceTimeBy(WidgetTicks.SAID_FOR_MS + 1)
        }
        assertEquals(listOf(11L, 12L, 13L), marked)
        assertEquals(14L, widget.rows().first().first)
    }

    @Test
    fun `a second tap on the same button is not a second viewing`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        val sent = CompletableDeferred<Unit>()
        val send = answer
        answer = { tapped, onSent -> sent.await(); send(tapped, onSent) }
        launch { widget.ticks.tick(tap(1, 11)) }
        launch { widget.ticks.tick(tap(1, 11)) }
        runCurrent()
        sent.complete(Unit)
        runCurrent()
        widget.ticks.tick(tap(1, 11))
        assertEquals(listOf(11L), marked)
    }

    @Test
    fun `two series marked one after the other each keep their own row`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        widget.ticks.tick(tap(1, 11))
        widget.ticks.tick(tap(2, 21))
        assertEquals(listOf(11L to Phase.MARKED, 21L to Phase.MARKED), widget.rows())
        widget.ticks.undo(tap(1, 11), 911)
        assertEquals(listOf(911L), undone)
        assertEquals(21L to Phase.MARKED, widget.rows().last())
    }

    @Test
    fun `an episode watched elsewhere since is not watched again`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        now = now.plus(Duration.ofHours(3))
        // Plex has recorded it; the widget still shows it.
        server = listOf(entry(1, 12), entry(2, 21))
        assertNull(widget.ticks.tick(tap(1, 11)))
        assertEquals(emptyList<Long>(), marked)
        assertEquals(listOf(12L to null, 21L to null), widget.rows())
    }

    @Test
    fun `an old list that still holds is marked from`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        now = now.plus(Duration.ofHours(3))
        assertEquals(Written.Sent, widget.ticks.tick(tap(1, 11)))
        assertEquals(listOf(11L), marked)
    }

    @Test
    fun `without a connection the tap counts as it is`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        now = now.plus(Duration.ofHours(3))
        reachable = false
        answer = { tapped, _ ->
            marked += tapped.episodeId
            server = server.filterNot { it.episodeId == tapped.episodeId }
            Written.Queued
        }
        assertEquals(Written.Queued, widget.ticks.tick(tap(1, 11)))
        assertEquals(listOf(11L to Phase.MARKED, 21L to null), widget.rows())
        // Nothing on the server yet, so nothing to take back.
        assertNull(widget.ticks.marks.value.single().eventId)
        advanceTimeBy(WidgetTicks.SAID_FOR_MS + 1)
        assertEquals(listOf(21L to null), widget.rows())
    }

    @Test
    fun `a refused mark says so and gives the button back`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        val send = answer
        answer = { _, _ -> Written.Failed(ApiResult.Failure.NotFound) }
        widget.ticks.tick(tap(1, 11))
        assertEquals(11L to Phase.REFUSED, widget.rows().first())
        assertTrue(widget.ticks.marks.value.single().mayBeMarked)

        answer = send
        widget.ticks.tick(tap(1, 11))
        assertEquals(listOf(11L), marked)
        assertEquals(11L to Phase.MARKED, widget.rows().first())
    }

    @Test
    fun `undo brings the episode back`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        widget.ticks.tick(tap(1, 11))
        server = listOf(entry(1, 11), entry(2, 21))
        widget.ticks.undo(tap(1, 11), 911)
        assertEquals(listOf(911L), undone)
        assertEquals(listOf(11L to null, 21L to null), widget.rows())
    }

    @Test
    fun `an undo that failed says so and can be tried again`() = runTest {
        val widget = widget().also { it.contents.refresh() }
        widget.ticks.tick(tap(1, 11))
        undoAnswer = ApiResult.Failure.Offline
        widget.ticks.undo(tap(1, 11), 911)
        assertEquals(11L to Phase.REFUSED, widget.rows().first())
        // Still watched, so not to be marked: the button is Undo, not the check.
        assertEquals(911L, widget.ticks.marks.value.single().eventId)
        widget.ticks.tick(tap(1, 11))
        assertEquals(listOf(11L), marked)

        undoAnswer = ApiResult.Success(Unit)
        widget.ticks.undo(tap(1, 11), 911)
        assertEquals(listOf(911L, 911L), undone)
        assertEquals(emptyList<WidgetMark>(), widget.ticks.marks.value)
    }

    @Test
    fun `undo works on a row drawn before the app was restarted`() = runTest {
        val widget = widget()
        widget.ticks.undo(tap(1, 11), 911)
        assertEquals(listOf(911L), undone)
    }

    @Test
    fun `the last episode of the last series keeps its row while it can be undone`() = runTest {
        server = listOf(entry(1, 11))
        answer = { _, onSent -> server = emptyList(); onSent(911); Written.Sent }
        val widget = widget().also { it.contents.refresh() }
        widget.ticks.tick(tap(1, 11))
        assertEquals(listOf(11L to Phase.MARKED), widget.rows())
        advanceTimeBy(WidgetTicks.SAID_FOR_MS + 1)
        assertEquals(emptyList<Pair<Long, Phase?>>(), widget.rows())
    }

    @Test
    fun `a marked row stays in its place when its series has left the list`() {
        val mark = WidgetMark(entry(2, 21), place = 1, phase = Phase.MARKED, eventId = 921)
        val rows = upNextRows(listOf(entry(1, 11), entry(3, 31)), listOf(mark))
        assertEquals(listOf(11L, 21L, 31L), rows.map { it.entry.episodeId })
        assertEquals(listOf(null, mark, null), rows.map { it.mark })
    }

    private fun entry(titleId: Long, episodeId: Long) = UpNextWidgetEntry(
        titleId = titleId,
        episodeId = episodeId,
        title = "Series $titleId",
        episodeCode = "S01E01",
        episodeName = null,
        watchedEpisodes = 0,
        airedEpisodes = 10,
    )
}
