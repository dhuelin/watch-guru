package dev.huelin.watchguru.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The library is read to its last page, not only its first (#400). */
class EveryPageTest {

    private val asked = mutableListOf<Int>()

    private suspend fun read(vararg pages: List<Long>, maxPages: Int = 10): ApiResult<List<Long>> =
        everyPage(pageSize = 2, maxPages = maxPages, id = { it }) { page ->
            asked += page
            ApiResult.Success(pages.getOrElse(page) { emptyList() })
        }

    @Test
    fun `a full page asks for the next`() = runTest {
        assertEquals(ApiResult.Success(listOf(1L, 2L, 3L)), read(listOf(1L, 2L), listOf(3L)))
        assertEquals(listOf(0, 1), asked)
    }

    @Test
    fun `an empty page ends it`() = runTest {
        // A library of exactly two full pages: the third comes back empty.
        assertEquals(ApiResult.Success(listOf(1L, 2L, 3L, 4L)), read(listOf(1L, 2L), listOf(3L, 4L)))
        assertEquals(listOf(0, 1, 2), asked)
    }

    @Test
    fun `a row on two pages is kept once`() = runTest {
        // A title added between two requests moves every row down by one, so
        // the second page starts with the row the first ended on.
        assertEquals(ApiResult.Success(listOf(1L, 2L, 3L)), read(listOf(1L, 2L), listOf(2L, 3L), listOf()))
    }

    @Test
    fun `a page that fails fails the read`() = runTest {
        val result = everyPage<Long>(pageSize = 2, maxPages = 10, id = { it }) { page ->
            if (page == 0) ApiResult.Success(listOf(1L, 2L)) else ApiResult.Failure.Offline
        }

        assertEquals(ApiResult.Failure.Offline, result)
    }

    @Test
    fun `it stops at the last page allowed`() = runTest {
        read(listOf(1L, 2L), listOf(3L, 4L), listOf(5L, 6L), maxPages = 2)

        assertEquals(listOf(0, 1), asked)
    }
}
