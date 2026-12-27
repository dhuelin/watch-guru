package dev.huelin.watchguru.ui.history

import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.data.ApiResult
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

    /** What was asked for, in order: page and size. */
    private val asked = mutableListOf<Pair<Int, Int>>()

    /** A history of these viewings, newest first, handed out by position. */
    private fun history(vararg ids: Long): HistoryFetch = { page, size ->
        asked += page to size
        ApiResult.Success(ids.drop(page * size).take(size).map(::event))
    }

    private fun ids() = pages.rows.map { it.id }

    private fun shown() = pages.shown.map { it.id }

    @Test
    fun `the next page is added under the first`() = runTest {
        assertEquals(HistoryPages.Loaded.Done, pages.first(history(1, 2, 3, 4, 5)))
        assertEquals(listOf(1L, 2L), ids())
        assertEquals(HistoryEnd.MORE, pages.end.value)

        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(HistoryEnd.MORE, pages.end.value)

        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), ids())
        assertEquals(HistoryEnd.COMPLETE, pages.end.value)
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), asked)
    }

    @Test
    fun `nothing is asked once everything is here`() = runTest {
        pages.first(history(1))
        assertEquals(HistoryEnd.COMPLETE, pages.end.value)

        assertFalse(pages.more())
        assertFalse(pages.more(retry = true))

        assertEquals(listOf(0 to 2), asked)
    }

    @Test
    fun `an empty page ends a history of exactly two pages`() = runTest {
        pages.first(history(1, 2, 3, 4))
        pages.more()
        assertEquals(HistoryEnd.MORE, pages.end.value)

        assertFalse(pages.more())

        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(HistoryEnd.COMPLETE, pages.end.value)
    }

    @Test
    fun `a row on two pages is kept once`() = runTest {
        // A viewing synced between two requests moves every row down by
        // one, so the second page starts with the row the first ended on.
        val moved: HistoryFetch = { page, _ ->
            ApiResult.Success((if (page == 0) listOf(1L, 2L) else listOf(2L, 3L)).map(::event))
        }
        pages.first(moved)

        pages.more()

        assertEquals(listOf(1L, 2L, 3L), ids())
    }

    @Test
    fun `a page that fails keeps the rows and waits for the button`() = runTest {
        var offline = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { page, size -> if (offline) ApiResult.Failure.Offline else source(page, size) }

        offline = true
        assertFalse(pages.more())
        assertEquals(listOf(1L, 2L), ids())
        assertEquals(HistoryEnd.FAILED, pages.end.value)

        // Scrolling does not ask again; the rows near the end are still on screen.
        offline = false
        assertFalse(pages.more())
        assertEquals(listOf(0 to 2), asked)

        assertTrue(pages.more(retry = true))
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(HistoryEnd.MORE, pages.end.value)
        assertEquals(listOf(0 to 2, 1 to 2), asked)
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
        assertEquals(listOf(1 to 2), asked)
        assertEquals(HistoryEnd.COMPLETE, pages.end.value)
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
        assertEquals(listOf(0 to 8, 1 to 8), asked)
        assertEquals(all.take(16), ids())
        assertEquals(HistoryEnd.MORE, pages.end.value)

        // And the next page is the one after those sixteen rows.
        asked.clear()
        pages.more()
        assertEquals(listOf(8 to 2), asked)
        assertEquals(all.take(18), ids())
    }

    @Test
    fun `a reload that reaches the end is complete`() = runTest {
        var source = history(1, 2, 3, 4, 5)
        pages.first { page, size -> source(page, size) }
        pages.more()
        pages.more()

        // One of the five was deleted.
        source = history(1, 2, 4, 5)
        asked.clear()
        pages.again()

        assertEquals(listOf(0 to 8), asked)
        assertEquals(listOf(1L, 2L, 4L, 5L), ids())
        assertEquals(HistoryEnd.COMPLETE, pages.end.value)
        assertFalse(pages.more())
    }

    @Test
    fun `a reload of a single page asks for that page`() = runTest {
        pages.first(history(1, 2, 3))

        asked.clear()
        pages.again()

        assertEquals(listOf(0 to 2), asked)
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
        pages.first { page, size -> if (offline) ApiResult.Failure.Offline else source(page, size) }
        pages.more()

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
        assertEquals(HistoryEnd.MORE, pages.end.value)

        offline = false
        asked.clear()
        assertTrue(pages.more())
        assertEquals(listOf(2 to 2), asked)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), ids())
    }

    @Test
    fun `a reload of a single page that fails keeps that page`() = runTest {
        var offline = false
        val source = history(1, 2, 3)
        pages.first { page, size -> if (offline) ApiResult.Failure.Offline else source(page, size) }

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())

        assertEquals(listOf(1L, 2L), ids())
        assertEquals(HistoryEnd.MORE, pages.end.value)
    }

    @Test
    fun `a first page that fails still decides what a reload asks`() = runTest {
        pages.first(history(1, 2, 3))
        var online = false
        val series = history(11, 12, 13)
        // A filter was changed, and its first page failed.
        pages.first { page, size -> if (online) series(page, size) else ApiResult.Failure.Offline }

        online = true
        asked.clear()
        assertEquals(HistoryPages.Loaded.Done, pages.again())

        assertEquals(listOf(0 to 2), asked)
        assertEquals(listOf(11L, 12L), ids())
    }

    @Test
    fun `a row on two wide pages of a reload is kept once`() = runTest {
        var moved = false
        val before = history(*LongArray(30) { it + 1L })
        pages.first { page, size ->
            when {
                !moved -> before(page, size)
                // A viewing arrived between the two wide pages: the second
                // starts with row 8 again.
                page == 0 -> ApiResult.Success((1L..8L).map(::event))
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
        one.first { page, size ->
            asked += page to size
            ApiResult.Success((1..size).map { event(page.toLong() * size + it) })
        }
        repeat(120) { one.more() }
        assertEquals(121, one.rows.size)

        asked.clear()
        one.again()

        // Twenty-five wide pages of four rows, not the thirty-one it would take.
        assertEquals(25, asked.size)
        assertEquals(100, one.rows.size)
        assertEquals(HistoryEnd.MORE, one.end.value)

        asked.clear()
        one.more()
        assertEquals(listOf(100 to 1), asked)
    }

    @Test
    fun `a first page overtaken by a newer one is replaced`() = runTest {
        val slow = CompletableDeferred<Unit>()
        val films = history(1, 2, 3)
        var overtaken: HistoryPages.Loaded? = null
        val old = launch {
            overtaken = pages.first { page, size ->
                slow.await()
                films(page, size)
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
        assertEquals(HistoryEnd.MORE, pages.end.value)
    }

    @Test
    fun `a reload overtaken by a new first page stops and leaves the new rows`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var hold = false
        val source = history(*LongArray(30) { it + 1L })
        pages.first { page, size ->
            if (hold && page == 1) slow.await()
            source(page, size)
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
        pages.first { page, size ->
            if (hold) {
                slow.await()
                ApiResult.Failure.Offline
            } else {
                source(page, size)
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
            pages.first { page, size ->
                if (calls++ == 0) {
                    slow.await()
                    films(page, size)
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
        assertEquals(HistoryEnd.COMPLETE, pages.end.value)
    }

    @Test
    fun `the page after a reload of a single page is the second`() = runTest {
        pages.first(history(1, 2, 3, 4, 5))
        pages.again()

        asked.clear()
        assertTrue(pages.more())

        assertEquals(listOf(1 to 2), asked)
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `a reload that fails while a page is on its way leaves no spinner`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var offline = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { page, size ->
            when {
                offline -> ApiResult.Failure.Offline
                page > 0 -> {
                    slow.await()
                    source(page, size)
                }
                else -> source(page, size)
            }
        }
        val more = launch { pages.more() }
        runCurrent()
        assertEquals(HistoryEnd.LOADING, pages.end.value)

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())
        slow.complete(Unit)
        more.join()

        assertEquals(HistoryEnd.MORE, pages.end.value)
        assertEquals(listOf(1L, 2L), ids())
        offline = false
        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `a page that arrives after a new first page is dropped`() = runTest {
        val slow = CompletableDeferred<Unit>()
        val old: HistoryFetch = { page, _ ->
            if (page > 0) slow.await()
            ApiResult.Success(listOf(page * 2 + 1L, page * 2 + 2L).map(::event))
        }
        pages.first(old)
        val more = launch { pages.more() }
        runCurrent()
        assertEquals(HistoryEnd.LOADING, pages.end.value)

        pages.first(history(11, 12, 13))
        slow.complete(Unit)
        more.join()

        assertEquals(listOf(11L, 12L), ids())
        assertEquals(HistoryEnd.MORE, pages.end.value)
    }

    @Test
    fun `no page is asked while the rows are being replaced`() = runTest {
        val slow = CompletableDeferred<Unit>()
        pages.first(history(1, 2, 3, 4, 5))
        val second = history(11, 12, 13)
        val replacing = launch {
            pages.first { page, size ->
                slow.await()
                second(page, size)
            }
        }
        runCurrent()

        asked.clear()
        assertFalse(pages.more())
        assertEquals(emptyList<Pair<Int, Int>>(), asked)

        slow.complete(Unit)
        replacing.join()
        assertEquals(listOf(11L, 12L), ids())
    }


    @Test
    fun `no page is asked while a reload is on its way`() = runTest {
        val slow = CompletableDeferred<Unit>()
        var hold = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { page, size ->
            // Only the reload's own request waits.
            if (hold && page == 0) slow.await()
            source(page, size)
        }
        hold = true
        val reload = launch { pages.again() }
        runCurrent()

        asked.clear()
        assertFalse(pages.more())
        assertEquals(emptyList<Pair<Int, Int>>(), asked)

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
        pages.first { page, size -> if (offline) ApiResult.Failure.Offline else films(page, size) }

        offline = false
        asked.clear()
        assertFalse(pages.more())
        assertFalse(pages.more(retry = true))

        assertEquals(emptyList<Pair<Int, Int>>(), asked)
        assertEquals(emptyList<Long>(), ids())
    }

    @Test
    fun `a page that is cancelled leaves the foot ready to ask again`() = runTest {
        val never = CompletableDeferred<Unit>()
        val source = history(1, 2, 3, 4, 5)
        var hang = false
        pages.first { page, size ->
            if (hang) never.await()
            source(page, size)
        }
        hang = true
        val more = launch { pages.more() }
        runCurrent()
        assertEquals(HistoryEnd.LOADING, pages.end.value)

        more.cancel()
        more.join()

        assertEquals(HistoryEnd.MORE, pages.end.value)
        hang = false
        assertTrue(pages.more())
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `full pages of rows already here end at the button, not in a loop`() = runTest {
        // Whatever page is asked, the same two rows come back.
        val stuck: HistoryFetch = { page, size ->
            asked += page to size
            ApiResult.Success(listOf(1L, 2L).map(::event))
        }
        pages.first(stuck)

        asked.clear()
        assertFalse(pages.more())

        assertEquals(5, asked.size)
        assertEquals(HistoryEnd.FAILED, pages.end.value)
        assertEquals(listOf(1L, 2L), ids())
    }

    @Test
    fun `a full page of rows already here asks for the one after it at once`() = runTest {
        // Two viewings arrived on top while the first page was on screen.
        val shifted: HistoryFetch = { page, _ ->
            ApiResult.Success(
                when (page) {
                    0 -> listOf(1L, 2L)
                    1 -> listOf(1L, 2L)
                    else -> listOf(3L)
                }.map(::event),
            )
        }
        pages.first(shifted)

        assertTrue(pages.more())

        assertEquals(listOf(1L, 2L, 3L), ids())
        assertEquals(HistoryEnd.COMPLETE, pages.end.value)
    }

    @Test
    fun `the button after repeated pages carries on where they stopped`() = runTest {
        // Ten viewings arrived on top: pages 1 to 5 hold rows that are here.
        val shifted: HistoryFetch = { page, size ->
            asked += page to size
            ApiResult.Success((if (page < 6) listOf(1L, 2L) else listOf(3L, 4L)).map(::event))
        }
        pages.first(shifted)
        assertFalse(pages.more())
        assertEquals(HistoryEnd.FAILED, pages.end.value)

        asked.clear()
        assertTrue(pages.more(retry = true))

        assertEquals(listOf(6 to 2), asked)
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
