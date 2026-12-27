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
    fun `a reload that fails leaves nothing loaded, and the next one starts at the first page`() = runTest {
        var offline = false
        val source = history(1, 2, 3, 4, 5)
        pages.first { page, size -> if (offline) ApiResult.Failure.Offline else source(page, size) }
        pages.more()

        offline = true
        assertEquals(HistoryPages.Loaded.Failed(ApiResult.Failure.Offline), pages.again())
        assertEquals(emptyList<Long>(), ids())

        offline = false
        asked.clear()
        assertEquals(HistoryPages.Loaded.Done, pages.again())
        assertEquals(listOf(0 to 2), asked)
        assertEquals(listOf(1L, 2L), ids())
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

    private fun event(id: Long) = WatchEventResponse(
        id = id,
        primaryTitle = "Heat",
        rewatch = false,
        titleId = 1L,
        watchedAt = OffsetDateTime.parse("2026-10-12T20:00:00Z"),
    )
}
