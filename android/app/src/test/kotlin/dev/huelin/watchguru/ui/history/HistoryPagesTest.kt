package dev.huelin.watchguru.ui.history

import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.ui.components.ListEnd
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/** History goes on past its first page, a page at a time (#408). */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryPagesTest {

    /** Two rows a page, so a reload's wide page is eight. */
    private val pages = HistoryPages(pageSize = 2)

    /** What was asked for, in order: the row to go on from (0: none) and how many. */
    private val asked = mutableListOf<Pair<Long, Int>>()

    /** A history of these viewings, newest first, handed out from the row after the last one seen. */
    private fun history(vararg ids: Long): HistoryFetch = { after, size ->
        asked += (after?.id ?: 0L) to size
        ApiResult.Success(ids.drop(if (after == null) 0 else ids.indexOf(after.id) + 1).take(size).map(::event))
    }

    private fun ids() = pages.rows.map { it.id }

    private fun shown() = pages.shown.map { it.id }

    @Test
    fun `the next page is added under the first`() = runTest {
        assertEquals(HistoryPages.Loaded.Done, pages.first(history(1, 2, 3, 4, 5)))
        assertEquals(listOf(1L, 2L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)

        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)

        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), ids())
        assertEquals(ListEnd.COMPLETE, pages.end.value)
        assertEquals(listOf(0L to 2, 2L to 2, 4L to 2), asked)
    }

    @Test
    fun `nothing is asked once everything is here`() = runTest {
        pages.first(history(1))
        assertEquals(ListEnd.COMPLETE, pages.end.value)

        assertFalse(pages.more())
        assertFalse(pages.more(retry = true))

        assertEquals(listOf(0L to 2), asked)
    }

    @Test
    fun `an empty page ends a history of exactly two pages`() = runTest {
        pages.first(history(1, 2, 3, 4))
        pages.more()
        assertEquals(ListEnd.MORE, pages.end.value)

        assertFalse(pages.more())

        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(ListEnd.COMPLETE, pages.end.value)
    }

    @Test
    fun `a row on two pages is kept once`() = runTest {
        // Row 2 has a new date since: the server starts again a moment
        // before the old one.
        val moved: HistoryFetch = { after, _ ->
            ApiResult.Success((if (after == null) listOf(1L, 2L) else listOf(2L, 3L)).map(::event))
        }
        pages.first(moved)

        pages.more()

        assertEquals(listOf(1L, 2L, 3L), ids())
    }

    @Test
    fun `a page that fails keeps the rows and waits for the button`() = runTest {
        var offline = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { after, size -> if (offline) ApiResult.Failure.Offline else source(after, size) }

        offline = true
        assertFalse(pages.more())
        assertEquals(listOf(1L, 2L), ids())
        assertEquals(ListEnd.FAILED, pages.end.value)

        // Scrolling does not ask again; the rows near the end are still on screen.
        offline = false
        assertFalse(pages.more())
        assertEquals(listOf(0L to 2), asked)

        assertTrue(pages.more(retry = true))
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)
        assertEquals(listOf(0L to 2, 2L to 2), asked)
    }

    @Test
    fun `a new first page starts over, and later pages follow it`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.more()

        // A filter was changed: another history altogether.
        pages.first(history(11, 12, 13))
        assertEquals(listOf(11L, 12L), ids())

        asked.clear()
        pages.more()

        assertEquals(listOf(11L, 12L, 13L), ids())
        assertEquals(listOf(12L to 2), asked)
        assertEquals(ListEnd.COMPLETE, pages.end.value)
    }

    @Test
    fun `a reload reads as far down as was loaded, in wide pages`() = runTest {
        val all = LongArray(30) { it + 1L }
        pages.first(history(*all))
        repeat(5) { pages.more() }
        assertEquals(12, pages.rows.size)

        asked.clear()
        assertEquals(HistoryPages.Loaded.Done, pages.again())

        // Six pages of two were loaded: two wide pages of eight cover them.
        assertEquals(listOf(0L to 8, 8L to 8), asked)
        assertEquals(all.take(16), ids())
        assertEquals(ListEnd.MORE, pages.end.value)

        // And the next page is the one after those sixteen rows.
        asked.clear()
        pages.more()
        assertEquals(listOf(16L to 2), asked)
        assertEquals(all.take(18), ids())
    }

    @Test
    fun `a reload that reaches the end is complete`() = runTest {
        var source = history(1, 2, 3, 4, 5)
        pages.first { after, size -> source(after, size) }
        pages.more()
        pages.more()

        // One of the five was deleted.
        source = history(1, 2, 4, 5)
        asked.clear()
        pages.again()

        assertEquals(listOf(0L to 8), asked)
        assertEquals(listOf(1L, 2L, 4L, 5L), ids())
        assertEquals(ListEnd.COMPLETE, pages.end.value)
        assertFalse(pages.more())
    }

    @Test
    fun `a reload of a single page asks for that page`() = runTest {
        pages.first(history(1, 2, 3))

        asked.clear()
        pages.again()

        assertEquals(listOf(0L to 2), asked)
        assertEquals(listOf(1L, 2L), ids())
    }

    @Test
    fun `a first page that fails leaves nothing loaded`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.more()

        val loaded = pages.first { _, _ -> ApiResult.Failure.Offline }

        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), loaded)
        assertEquals(emptyList<Long>(), ids())
    }

    @Test
    fun `a reload that fails keeps what was loaded, and the next page follows it`() = runTest {
        var offline = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { after, size -> if (offline) ApiResult.Failure.Offline else source(after, size) }
        pages.more()

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)

        offline = false
        asked.clear()
        assertTrue(pages.more())
        assertEquals(listOf(4L to 2), asked)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), ids())
    }

    @Test
    fun `a refresh that fails keeps the list and its depth, and one that works starts over`() = runTest {
        var offline = false
        val source = history(1, 2, 3, 4, 5)
        val fetch: HistoryFetch = { after, size -> if (offline) ApiResult.Failure.Offline else source(after, size) }
        pages.first(fetch)
        pages.more()

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.refresh(fetch))
        assertTrue(pages.isLoaded)
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)

        offline = false
        assertEquals(HistoryPages.Loaded.Done, pages.refresh(fetch))
        assertEquals(listOf(1L, 2L), ids())
    }

    @Test
    fun `a refresh after the first page of other filters failed has no list to keep`() = runTest {
        pages.first(history(1, 2, 3))
        pages.first { _, _ -> ApiResult.Failure.Offline }

        pages.refresh { _, _ -> ApiResult.Failure.Offline }

        assertFalse(pages.isLoaded)
        assertEquals(emptyList<Long>(), ids())
    }

    @Test
    fun `the answer to a correction goes into its own row`() = runTest {
        pages.first(history(1, 2, 3))
        val corrected = pages.rows[1].copy(note = "Better the second time")

        pages.correct(corrected)

        assertEquals(listOf(1L, 2L), ids())
        assertEquals(corrected, pages.rows[1])
    }

    @Test
    fun `a corrected date moves its row, and the next page goes on as before`() = runTest {
        pages.first(history(1, 2, 3, 4))
        val newest = pages.rows[0].watchedAt

        pages.correct(pages.rows[1].copy(watchedAt = newest.plusHours(1)))
        assertEquals(listOf(2L, 1L), ids())

        pages.more()
        assertEquals(listOf(2L, 1L, 3L, 4L), ids())
    }

    @Test
    fun `a reload of a single page that fails keeps that page`() = runTest {
        var offline = false
        val source = history(1, 2, 3)
        pages.first { after, size -> if (offline) ApiResult.Failure.Offline else source(after, size) }

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())

        assertEquals(listOf(1L, 2L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)
    }

    @Test
    fun `a first page that fails still decides what a reload asks`() = runTest {
        pages.first(history(1, 2, 3))
        var online = false
        val series = history(11, 12, 13)
        // A filter was changed, and its first page failed.
        pages.first { after, size -> if (online) series(after, size) else ApiResult.Failure.Offline }

        online = true
        asked.clear()
        assertEquals(HistoryPages.Loaded.Done, pages.again())

        assertEquals(listOf(0L to 2), asked)
        assertEquals(listOf(11L, 12L), ids())
    }

    @Test
    fun `a row on two wide pages of a reload is kept once`() = runTest {
        var moved = false
        val before = history(*LongArray(30) { it + 1L })
        pages.first { after, size ->
            when {
                !moved -> before(after, size)
                // The second wide page starts with row 8 again.
                after == null -> ApiResult.Success((1L..8L).map(::event))
                else -> ApiResult.Success((8L..15L).map(::event))
            }
        }
        repeat(5) { pages.more() }

        moved = true
        pages.again()

        assertEquals((1L..15L).toList(), ids())
    }

    @Test
    fun `a reload stops at its cap`() = runTest {
        // One row a page, and a history that never ends.
        val one = HistoryPages(pageSize = 1)
        one.first { after, size ->
            val from = after?.id ?: 0L
            asked += from to size
            ApiResult.Success((1..size).map { event(from + it) })
        }
        repeat(120) { one.more() }
        assertEquals(121, one.rows.size)

        asked.clear()
        one.again()

        // Twenty-five wide pages of four rows, not the thirty-one it would take.
        assertEquals(25, asked.size)
        assertEquals(100, one.rows.size)
        assertEquals(ListEnd.MORE, one.end.value)

        asked.clear()
        one.more()
        assertEquals(listOf(100L to 1), asked)
    }

    @Test
    fun `a first page overtaken by a newer one is replaced`() = runTest {
        val slow = CompletableDeferred<Unit>()
        val films = history(1, 2, 3)
        var overtaken: HistoryPages.Loaded? = null
        val old = launch {
            overtaken = pages.first { after, size ->
                slow.await()
                films(after, size)
            }
        }
        runCurrent()

        assertEquals(HistoryPages.Loaded.Done, pages.first(history(11, 12, 13)))
        slow.complete(Unit)
        old.join()

        assertEquals(HistoryPages.Loaded.Replaced, overtaken)
        assertEquals(listOf(11L, 12L), ids())
        assertTrue(pages.more())
        assertEquals(listOf(11L, 12L, 13L), ids())
    }

    @Test
    fun `a first page that fails after a newer one loaded leaves the newer rows`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var overtaken: HistoryPages.Loaded? = null
        val old = launch {
            overtaken = pages.first { _, _ ->
                slow.await()
                ApiResult.Failure.Offline
            }
        }
        runCurrent()

        pages.first(history(11, 12, 13))
        slow.complete(Unit)
        old.join()

        assertEquals(HistoryPages.Loaded.Replaced, overtaken)
        assertEquals(listOf(11L, 12L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)
    }

    @Test
    fun `a reload overtaken by a new first page stops and leaves the new rows`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var hold = false
        val source = history(*LongArray(30) { it + 1L })
        pages.first { after, size ->
            if (hold && after != null) slow.await()
            source(after, size)
        }
        repeat(5) { pages.more() }
        hold = true
        var overtaken: HistoryPages.Loaded? = null
        val reload = launch { overtaken = pages.again() }
        runCurrent()

        pages.first(history(101, 102, 103))
        slow.complete(Unit)
        reload.join()

        assertEquals(HistoryPages.Loaded.Replaced, overtaken)
        assertEquals(listOf(101L, 102L), ids())
    }

    @Test
    fun `a reload that fails after a new first page loaded is replaced too`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var hold = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { after, size ->
            if (hold) {
                slow.await()
                ApiResult.Failure.Offline
            } else {
                source(after, size)
            }
        }
        pages.more()
        hold = true
        var overtaken: HistoryPages.Loaded? = null
        val reload = launch { overtaken = pages.again() }
        runCurrent()

        pages.first(history(11, 12, 13))
        slow.complete(Unit)
        reload.join()

        assertEquals(HistoryPages.Loaded.Replaced, overtaken)
        assertEquals(listOf(11L, 12L), ids())
    }

    @Test
    fun `a reload that overtakes the first page of another filter and fails keeps no rows of the old one`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.more()

        // A filter was changed. Its first page is on its way when the reload
        // after a delete begins, and that reload fails.
        val slow = CompletableDeferred<Unit>()
        val films = history(11, 12, 13, 14, 15)
        var calls = 0
        val first = launch {
            pages.first { after, size ->
                if (calls++ == 0) {
                    slow.await()
                    films(after, size)
                } else {
                    ApiResult.Failure.Offline
                }
            }
        }
        runCurrent()

        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())
        slow.complete(Unit)
        first.join()

        // Not the rows of the old filter under the new one.
        assertEquals(emptyList<Long>(), ids())
        assertFalse(pages.isLoaded)
    }

    @Test
    fun `a first page that found nothing is loaded all the same`() = runTest {
        pages.first(history())

        assertTrue(pages.isLoaded)
        assertEquals(ListEnd.COMPLETE, pages.end.value)
    }

    @Test
    fun `the page after a reload of a single page is the second`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.again()

        asked.clear()
        assertTrue(pages.more())

        assertEquals(listOf(2L to 2), asked)
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `a reload that fails while a page is on its way leaves no spinner`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var offline = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { after, size ->
            when {
                offline -> ApiResult.Failure.Offline
                after != null -> {
                    slow.await()
                    source(after, size)
                }
                else -> source(after, size)
            }
        }
        val more = launch { pages.more() }
        runCurrent()
        assertEquals(ListEnd.LOADING, pages.end.value)

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())
        slow.complete(Unit)
        more.join()

        assertEquals(ListEnd.MORE, pages.end.value)
        assertEquals(listOf(1L, 2L), ids())
        offline = false
        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `a page that arrives after a new first page is dropped`() = runTest {
        val slow = CompletableDeferred<Unit>()
        val old: HistoryFetch = { after, _ ->
            if (after != null) slow.await()
            val from = after?.id ?: 0L
            ApiResult.Success(listOf(from + 1, from + 2).map(::event))
        }
        pages.first(old)
        val more = launch { pages.more() }
        runCurrent()
        assertEquals(ListEnd.LOADING, pages.end.value)

        pages.first(history(11, 12, 13))
        slow.complete(Unit)
        more.join()

        assertEquals(listOf(11L, 12L), ids())
        assertEquals(ListEnd.MORE, pages.end.value)
    }

    @Test
    fun `no page is asked while the rows are being replaced`() = runTest {
        val slow = CompletableDeferred<Unit>()
        pages.first(history(1, 2, 3, 4, 5))
        val second = history(11, 12, 13)
        val replacing = launch {
            pages.first { after, size ->
                slow.await()
                second(after, size)
            }
        }
        runCurrent()

        asked.clear()
        assertFalse(pages.more())
        assertEquals(emptyList<Pair<Long, Int>>(), asked)

        slow.complete(Unit)
        replacing.join()
        assertEquals(listOf(11L, 12L), ids())
    }


    @Test
    fun `no page is asked while a reload is on its way`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var hold = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { after, size ->
            // Only the reload's own request waits.
            if (hold && after == null) slow.await()
            source(after, size)
        }
        hold = true
        val reload = launch { pages.again() }
        runCurrent()

        asked.clear()
        assertFalse(pages.more())
        assertEquals(emptyList<Pair<Long, Int>>(), asked)

        slow.complete(Unit)
        reload.join()
        assertEquals(listOf(1L, 2L), ids())
    }

    @Test
    fun `no page is asked after a first page failed`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        var offline = true
        val films = history(11, 12, 13)
        // A filter was changed, and its first page failed: the error page is up.
        pages.first { after, size -> if (offline) ApiResult.Failure.Offline else films(after, size) }

        offline = false
        asked.clear()
        assertFalse(pages.more())
        assertFalse(pages.more(retry = true))

        assertEquals(emptyList<Pair<Long, Int>>(), asked)
        assertEquals(emptyList<Long>(), ids())
    }

    @Test
    fun `a page that is cancelled leaves the foot ready to ask again`() = runTest {
        val never = CompletableDeferred<Unit>()
        val source = history(1, 2, 3, 4, 5)
        var hang = false
        pages.first { after, size ->
            if (hang) never.await()
            source(after, size)
        }
        hang = true
        val more = launch { pages.more() }
        runCurrent()
        assertEquals(ListEnd.LOADING, pages.end.value)

        more.cancel()
        more.join()

        assertEquals(ListEnd.MORE, pages.end.value)
        hang = false
        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `full pages of rows already here end at the button, not in a loop`() = runTest {
        // Whatever is asked, the same two rows come back.
        val stuck: HistoryFetch = { after, size ->
            asked += (after?.id ?: 0L) to size
            ApiResult.Success(listOf(1L, 2L).map(::event))
        }
        pages.first(stuck)

        asked.clear()
        assertFalse(pages.more())

        assertEquals(5, asked.size)
        assertEquals(ListEnd.FAILED, pages.end.value)
        assertEquals(listOf(1L, 2L), ids())
    }

    @Test
    fun `a full page of rows already here asks for the one after it at once`() = runTest {
        // Row 2 was deleted, and shared its moment with the others: the
        // server starts at the first of that moment.
        val shifted: HistoryFetch = { after, _ ->
            ApiResult.Success(
                when (after?.id) {
                    null -> listOf(1L, 2L)
                    2L -> listOf(2L, 1L)
                    else -> listOf(3L)
                }.map(::event),
            )
        }
        pages.first(shifted)

        assertTrue(pages.more())

        assertEquals(listOf(1L, 2L, 3L), ids())
        assertEquals(ListEnd.COMPLETE, pages.end.value)
    }

    @Test
    fun `the button after repeated pages carries on where they stopped`() = runTest {
        val shifted: HistoryFetch = { after, size ->
            asked += (after?.id ?: 0L) to size
            ApiResult.Success((if (asked.size <= 6) listOf(1L, 2L) else listOf(3L, 4L)).map(::event))
        }
        pages.first(shifted)
        assertFalse(pages.more())
        assertEquals(ListEnd.FAILED, pages.end.value)

        val before = asked.size
        assertTrue(pages.more(retry = true))

        assertEquals(listOf(2L to 2), asked.drop(before))
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `a row being deleted stays hidden through the next page and a reload`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.hide(1) // sent to the server, not answered
        pages.hide(2) // waiting for its undo
        assertEquals(emptyList<Long>(), shown())

        pages.more()
        assertEquals(listOf(3L, 4L), shown())

        pages.again()
        assertEquals(listOf(3L, 4L, 5L), shown())
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), ids())
    }

    @Test
    fun `an undo puts the row back where it was`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.more()
        pages.hide(3)
        assertEquals(listOf(1L, 2L, 4L), shown())

        pages.unhide(3)

        assertEquals(listOf(1L, 2L, 3L, 4L), shown())
    }

    @Test
    fun `an undo brings back its own row only`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.hide(1) // sent to the server, not answered
        pages.hide(2) // waiting for its undo

        pages.unhide(2)

        assertEquals(listOf(2L), shown())
    }

    private fun event(id: Long) = WatchEventResponse(
        id = id,
        primaryTitle = "Heat",
        rewatch = false,
        titleId = 1L,
        watchedAt = OffsetDateTime.parse("2026-10-12T20:00:00Z"),
    )
}
