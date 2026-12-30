package dev.huelin.watchguru.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list as last seen while a first load is slow (#439). */
@OptIn(ExperimentalCoroutinesApi::class)
class KeptCopyTest {

    private val shown = mutableListOf<String>()

    @Test
    fun `a slow answer has the copy shown first`() = runTest {
        val load = async {
            withKeptCopyMeanwhile(kept = { "copy" }, show = { shown += "$it at $currentTime" }) {
                delay(20_000)
                "answer"
            }
        }

        assertEquals("answer", load.await())
        assertEquals(listOf("copy at 5000"), shown)
        assertEquals(20_000, currentTime)
    }

    @Test
    fun `a quick answer does not`() = runTest {
        withKeptCopyMeanwhile(kept = { "copy" }, show = { shown += it }) { delay(4_999) }

        // Nor afterwards, and nothing is left waiting for it.
        delay(10_000)
        assertTrue(shown.isEmpty())
    }

    @Test
    fun `without a copy nothing is shown`() = runTest {
        withKeptCopyMeanwhile(kept = { null }, show = { copy: String -> shown += copy }) { delay(20_000) }

        assertTrue(shown.isEmpty())
    }

    @Test
    fun `an answer that lands while the copy is read wins`() = runTest {
        val read = CompletableDeferred<String>()
        withKeptCopyMeanwhile(kept = { read.await() }, show = { shown += it }) { delay(6_000) }
        read.complete("copy")
        delay(1)

        assertTrue(shown.isEmpty())
    }
}
