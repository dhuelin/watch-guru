package dev.huelin.watchguru.data

/**
 * Reads a paged list to its end (#400).
 *
 * The server hands the library out a page at a time, newest first. Each row
 * is kept once: a title added while the pages are being read moves every
 * later row down by one, so the next page starts with the row the last one
 * ended on.
 *
 * A page that fails fails the read: half a list is not handed back as all of
 * it.
 *
 * @param pageSize what each page is asked for; a page with fewer rows was the last.
 * @param maxPages where to stop whatever the server says.
 */
internal suspend fun <T> everyPage(
    pageSize: Int,
    maxPages: Int,
    id: (T) -> Long,
    load: suspend (page: Int) -> ApiResult<List<T>>,
): ApiResult<List<T>> {
    val rows = mutableListOf<T>()
    val seen = mutableSetOf<Long>()
    for (page in 0 until maxPages) {
        when (val result = load(page)) {
            is ApiResult.Success -> {
                result.value.filterTo(rows) { seen.add(id(it)) }
                if (result.value.size < pageSize) break
            }
            is ApiResult.Failure -> return result
        }
    }
    return ApiResult.Success(rows)
}
