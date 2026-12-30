package dev.huelin.watchguru.ui.history

import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.ui.components.ListEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The rows after one row (null: the newest ones), for one set of filters. */
internal typealias HistoryFetch = suspend (after: WatchEventResponse?, size: Int) -> ApiResult<List<WatchEventResponse>>

/**
 * The part of the timeline that is loaded, and where its next page starts
 * (#408).
 *
 * Newest first, and each page goes on from the last row of the one before
 * (#514): a viewing that arrives while the pages are being read (a sync, an
 * import) moves every later row down, and by number the next page would
 * start with rows that are here already. Each row is still kept once: where
 * that last row was deleted since, the server starts a moment before it.
 *
 * Every page follows the first: it is asked with the filters the first page
 * was asked with, whatever the filter row says by then. A query still being
 * typed must not decide what is added under rows it did not find.
 *
 * A row being deleted is hidden, not taken out: a page or a reload that
 * arrives meanwhile must not bring it back, and an undo or a delete that
 * fails must find it where it was.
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

        /**
         * A first page that failed leaves nothing loaded; a refresh or a
         * reload that failed leaves the rows it found. [isLoaded] says which.
         */
        data class Failed(val failure: ApiResult.Failure) : Loaded

        /** A newer load began meanwhile and owns the rows. */
        data object Replaced : Loaded
    }

    /** Everything that is loaded, hidden rows too. */
    var rows: List<WatchEventResponse> = emptyList()
        private set

    /** The rows for the screen: the loaded ones without those being deleted. */
    val shown: List<WatchEventResponse>
        get() = if (hidden.isEmpty()) rows else rows.filterNot { it.id in hidden }

    /**
     * Rows a delete took off the screen: one waiting for its undo, or sent
     * to the server and not refused. An id stays after the server deleted
     * its row, which costs nothing: ids are not used twice.
     */
    private val hidden = mutableSetOf<Long>()

    private val _end = MutableStateFlow(ListEnd.MORE)
    val end: StateFlow<ListEnd> = _end.asStateFlow()

    /** What the rows were asked with, and every later page is. */
    private var fetch: HistoryFetch? = null

    /**
     * Whether a first page arrived for what is asked now, so that [rows]
     * (none, if it found nothing) belong to it. Not while the first page for
     * other filters is on its way, nor after it failed: the rows still here
     * then were asked with the filters before.
     */
    var isLoaded = false
        private set

    /** The last row of the last page read, which the next one goes on from. */
    private var last: WatchEventResponse? = null

    /** Counts first pages and reloads; an answer to an older one is dropped. */
    private var generation = 0

    /** Whether a first page or a reload is on its way. */
    private var replacing = false

    /** The first page, in place of whatever was loaded. */
    suspend fun first(fetch: HistoryFetch): Loaded = first(fetch, keeps = false)

    /**
     * The first page again, with the filters the rows here were asked for
     * with (a pull): if it fails they stay, as after a reload.
     */
    suspend fun refresh(fetch: HistoryFetch): Loaded = first(fetch, keeps = isLoaded)

    private suspend fun first(fetch: HistoryFetch, keeps: Boolean): Loaded {
        val mine = begin()
        this.fetch = fetch
        if (!keeps) isLoaded = false
        return when (val result = fetch(null, pageSize)) {
            is ApiResult.Success -> settle(mine, result.value, last = result.value.lastOrNull(), full = result.value.size >= pageSize)
            is ApiResult.Failure -> if (keeps) kept(mine, result) else failed(mine, result)
        }
    }

    /**
     * The same rows again, as far down as they were loaded: after an edit or
     * a delete the list must not shrink back to its first page under the
     * row that was touched.
     *
     * Asked four pages at a time, the most the server gives in one answer,
     * and no further than [MAX_WIDE_PAGES] of those. If it fails, the rows
     * and their depth stay as they were and the screen keeps its list; a
     * page that was on its way is dropped, and the foot asks for it again.
     */
    suspend fun again(): Loaded {
        val fetch = fetch ?: return Loaded.Done
        // The rows here were asked with other filters: there is nothing of
        // this fetch to read again, and nothing to keep if it fails.
        if (!isLoaded) return first(fetch)
        val mine = begin()
        val one = rows.size <= pageSize
        val size = if (one) pageSize else pageSize * WIDE
        val wanted = if (one) 1 else minOf((rows.size + size - 1) / size, MAX_WIDE_PAGES)
        val read = mutableListOf<WatchEventResponse>()
        val seen = mutableSetOf<Long>()
        var last: WatchEventResponse? = null
        var page = 0
        var full = true
        while (full && page < wanted) {
            when (val result = fetch(last, size)) {
                is ApiResult.Success -> {
                    if (mine != generation) return Loaded.Replaced
                    result.value.filterTo(read) { seen.add(it.id) }
                    last = result.value.lastOrNull() ?: last
                    full = result.value.size >= size
                    page++
                }
                is ApiResult.Failure -> return kept(mine, result)
            }
        }
        return settle(mine, read, last = last, full = full)
    }

    /**
     * The next page, added under the rows.
     *
     * Does nothing when everything is here, when a page is already on its
     * way, while the rows themselves are being replaced, or when no first
     * page is loaded. After a page that failed only [retry] asks again: the rows near the end stay on
     * screen, and asking each time one of them is drawn would never stop.
     *
     * @return whether the rows changed.
     */
    suspend fun more(retry: Boolean = false): Boolean {
        val fetch = fetch ?: return false
        val asked = _end.value == ListEnd.MORE || (retry && _end.value == ListEnd.FAILED)
        if (!asked || replacing || !isLoaded) return false

        val mine = generation
        val before = rows.size
        _end.value = ListEnd.LOADING
        try {
            var repeats = 0
            while (true) {
                val result = fetch(last, pageSize)
                if (mine != generation) return false
                if (result !is ApiResult.Success) {
                    _end.value = ListEnd.FAILED
                    break
                }
                val seen = rows.mapTo(HashSet()) { it.id }
                val fresh = result.value.filter { seen.add(it.id) }
                rows = rows + fresh
                last = result.value.lastOrNull() ?: last
                if (result.value.size < pageSize) {
                    _end.value = ListEnd.COMPLETE
                    break
                }
                if (fresh.isNotEmpty()) {
                    _end.value = ListEnd.MORE
                    break
                }
                // A full page of rows that are all here already: the row to
                // go on from was deleted since, and shared its moment with
                // many others. The next page is asked at once, because
                // nothing new on screen means nothing would ask for it;
                // after a few of those the button takes over rather than a
                // loop.
                if (++repeats >= MAX_REPEATS) {
                    _end.value = ListEnd.FAILED
                    break
                }
            }
        } catch (cancelled: CancellationException) {
            if (mine == generation && _end.value == ListEnd.LOADING) _end.value = ListEnd.MORE
            throw cancelled
        }
        return rows.size != before
    }

    /**
     * The server's answer to a correction, in its row at once: the reload
     * after it can take a while, and may fail. In the server's order too, as
     * another date moves the row within its day. Whether it still fits the
     * filters is the reload's to say, and so is where the next page starts.
     */
    fun correct(row: WatchEventResponse) {
        rows = rows.map { if (it.id == row.id) row else it }.sortedByDescending { it.watchedAt.toInstant() }
    }

    /** Takes a row off the screen; see [shown]. */
    fun hide(id: Long) {
        hidden += id
    }

    /** Puts a hidden row back where it was: an undo, or a delete the server refused. */
    fun unhide(id: Long) {
        hidden -= id
    }

    private fun begin(): Int {
        // A page on its way belongs to the rows being replaced.
        if (_end.value == ListEnd.LOADING) _end.value = ListEnd.MORE
        replacing = true
        return ++generation
    }

    private fun settle(mine: Int, read: List<WatchEventResponse>, last: WatchEventResponse?, full: Boolean): Loaded {
        if (mine != generation) return Loaded.Replaced
        replacing = false
        isLoaded = true
        rows = read
        this.last = last
        _end.value = if (full) ListEnd.MORE else ListEnd.COMPLETE
        return Loaded.Done
    }

    /** A refresh or a reload that failed leaves the rows and their depth alone. */
    private fun kept(mine: Int, failure: ApiResult.Failure): Loaded {
        if (mine != generation) return Loaded.Replaced
        replacing = false
        return Loaded.Failed(failure)
    }

    /**
     * A first page that failed: the screen shows the failure in place of
     * the list, so nothing counts as loaded and the next reload starts from
     * the first page.
     */
    private fun failed(mine: Int, failure: ApiResult.Failure): Loaded {
        if (mine != generation) return Loaded.Replaced
        replacing = false
        rows = emptyList()
        last = null
        _end.value = ListEnd.MORE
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
