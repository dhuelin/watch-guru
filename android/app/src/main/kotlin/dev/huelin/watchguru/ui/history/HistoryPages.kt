package dev.huelin.watchguru.ui.history

import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.data.ApiResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the foot of the timeline shows (#408). */
enum class HistoryEnd {
    /** There may be more: the last rows coming into view ask for it. */
    MORE,

    /** The next page is on its way. */
    LOADING,

    /** The next page failed. A button asks again; scrolling does not. */
    FAILED,

    /** Everything is here. */
    COMPLETE,
}

/** One page of the history, by position, for one set of filters. */
internal typealias HistoryFetch = suspend (page: Int, size: Int) -> ApiResult<List<WatchEventResponse>>

/**
 * The part of the timeline that is loaded, and where its next page starts
 * (#408).
 *
 * The server hands the history out by position, newest first. Each row is
 * kept once: a viewing that arrives while the pages are being read (a sync,
 * an import) moves every later row down, so the next page starts with rows
 * the last one ended on.
 *
 * Every page follows the first: it is asked with the filters the first page
 * was asked with, whatever the filter row says by then. A query still being
 * typed must not decide what is added under rows it did not find.
 *
 * Used from the main thread only, like the view model that owns it.
 *
 * @param pageSize rows a page; a page with fewer was the last.
 */
internal class HistoryPages(private val pageSize: Int = PAGE) {

    /** How a first page or a reload ended. */
    sealed interface Loaded {
        /** The rows are the ones asked for. */
        data object Done : Loaded

        /** Nothing is loaded now. */
        data class Failed(val failure: ApiResult.Failure) : Loaded

        /** A newer load began meanwhile and owns the rows. */
        data object Replaced : Loaded
    }

    var rows: List<WatchEventResponse> = emptyList()
        private set

    private val _end = MutableStateFlow(HistoryEnd.MORE)
    val end: StateFlow<HistoryEnd> = _end.asStateFlow()

    /** What the rows were asked with, and every later page is. */
    private var fetch: HistoryFetch? = null

    /** How many pages the rows stand for, which is the next one to ask for. */
    private var nextPage = 0

    /** Counts first pages and reloads; an answer to an older one is dropped. */
    private var generation = 0

    /** Whether a first page or a reload is on its way. */
    private var replacing = false

    /** The first page, in place of whatever was loaded. */
    suspend fun first(fetch: HistoryFetch): Loaded {
        val mine = begin()
        this.fetch = fetch
        return when (val result = fetch(0, pageSize)) {
            is ApiResult.Success -> settle(mine, result.value, pages = 1, full = result.value.size >= pageSize)
            is ApiResult.Failure -> failed(mine, result)
        }
    }

    /**
     * The same rows again, as far down as they were loaded: after an edit or
     * a delete the list must not shrink back to its first page under the
     * row that was touched.
     *
     * Asked four pages at a time, the most the server gives in one answer,
     * and no further than [MAX_WIDE_PAGES] of those.
     */
    suspend fun again(): Loaded {
        val fetch = fetch ?: return Loaded.Done
        if (nextPage <= 1) return first(fetch)

        val mine = begin()
        val wide = pageSize * WIDE
        val wanted = minOf((nextPage + WIDE - 1) / WIDE, MAX_WIDE_PAGES)
        val read = mutableListOf<WatchEventResponse>()
        val seen = mutableSetOf<Long>()
        var page = 0
        var full = true
        while (full && page < wanted) {
            when (val result = fetch(page, wide)) {
                is ApiResult.Success -> {
                    if (mine != generation) return Loaded.Replaced
                    result.value.filterTo(read) { seen.add(it.id) }
                    full = result.value.size >= wide
                    page++
                }
                is ApiResult.Failure -> return failed(mine, result)
            }
        }
        return settle(mine, read, pages = page * WIDE, full = full)
    }

    /**
     * The next page, added under the rows.
     *
     * Does nothing when everything is here, when a page is already on its
     * way, or while the rows themselves are being replaced. After a page
     * that failed only [retry] asks again: the rows near the end stay on
     * screen, and asking each time one of them is drawn would never stop.
     *
     * @return whether the rows changed.
     */
    suspend fun more(retry: Boolean = false): Boolean {
        val fetch = fetch ?: return false
        val asked = _end.value == HistoryEnd.MORE || (retry && _end.value == HistoryEnd.FAILED)
        if (!asked || replacing) return false

        val mine = generation
        val before = rows.size
        _end.value = HistoryEnd.LOADING
        try {
            var repeats = 0
            while (true) {
                val result = fetch(nextPage, pageSize)
                if (mine != generation) return false
                if (result !is ApiResult.Success) {
                    _end.value = HistoryEnd.FAILED
                    break
                }
                val seen = rows.mapTo(HashSet()) { it.id }
                val fresh = result.value.filter { seen.add(it.id) }
                rows = rows + fresh
                nextPage++
                if (result.value.size < pageSize) {
                    _end.value = HistoryEnd.COMPLETE
                    break
                }
                if (fresh.isNotEmpty()) {
                    _end.value = HistoryEnd.MORE
                    break
                }
                // A full page of rows that are all here already: a sync is
                // adding viewings faster than the pages are read. The next
                // page is asked at once, because nothing new on screen means
                // nothing would ask for it; after a few of those the button
                // takes over rather than a loop.
                if (++repeats >= MAX_REPEATS) {
                    _end.value = HistoryEnd.FAILED
                    break
                }
            }
        } catch (cancelled: CancellationException) {
            if (mine == generation && _end.value == HistoryEnd.LOADING) _end.value = HistoryEnd.MORE
            throw cancelled
        }
        return rows.size != before
    }

    private fun begin(): Int {
        // A page on its way belongs to the rows being replaced.
        if (_end.value == HistoryEnd.LOADING) _end.value = HistoryEnd.MORE
        replacing = true
        return ++generation
    }

    private fun settle(mine: Int, read: List<WatchEventResponse>, pages: Int, full: Boolean): Loaded {
        if (mine != generation) return Loaded.Replaced
        replacing = false
        rows = read
        nextPage = pages
        _end.value = if (full) HistoryEnd.MORE else HistoryEnd.COMPLETE
        return Loaded.Done
    }

    /**
     * The screen shows the failure in place of the list, so nothing counts
     * as loaded: the next reload starts from the first page.
     */
    private fun failed(mine: Int, failure: ApiResult.Failure): Loaded {
        if (mine != generation) return Loaded.Replaced
        replacing = false
        rows = emptyList()
        nextPage = 0
        _end.value = HistoryEnd.MORE
        return Loaded.Failed(failure)
    }

    companion object {
        /** Rows a page: the server's own default. */
        const val PAGE = 50

        /** How many rows from the end the next page is asked for. */
        const val AHEAD = 10

        /** A reload asks for this many pages in one answer (200 rows, the server's most). */
        private const val WIDE = 4

        /** A reload reads this many wide pages at most: 5,000 viewings. */
        private const val MAX_WIDE_PAGES = 25

        /** Full pages in a row with nothing new before the retry button takes over. */
        private const val MAX_REPEATS = 5
    }
}
