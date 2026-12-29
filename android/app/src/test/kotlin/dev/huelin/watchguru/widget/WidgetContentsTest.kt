package dev.huelin.watchguru.widget

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the home screen widgets show, and when they read again (#417). */
@OptIn(ExperimentalCoroutinesApi::class)
class WidgetContentsTest {

    private var now = Instant.parse("2026-12-29T18:00:00Z")
    private var reads = 0
    private var kept: String? = null
    private var next: suspend () -> WidgetReading<String> = { WidgetReading("read $reads", fresh = true) }
    private var fetch: suspend (String) -> List<String> = { listOf("art of $it") }

    private val contents = WidgetContents(
        signedOut = "signed out",
        bare = emptyList<String>(),
        kept = { kept },
        read = { reads += 1; next() },
        held = { state, inHand -> inHand.filter { it == "art of $state" } },
        fetch = { state, _ -> fetch(state) },
        clock = { now },
    )

    private val state get() = contents.shown.value?.state

    @Test
    fun `a refresh changes what is shown, also for whoever is looking already`() = runTest {
        assertNull(contents.shown.value)
        contents.refresh()
        assertEquals("read 1", state)
        contents.refresh()
        assertEquals("read 2", state)
        assertEquals(listOf("art of read 2"), contents.shown.value?.artwork)
    }

    @Test
    fun `the words are shown before their pictures have arrived`() = runTest {
        val picture = CompletableDeferred<Unit>()
        fetch = { picture.await(); listOf("art of $it") }
        val reading = launch { contents.refresh() }
        runCurrent()
        assertEquals("read 1", state)
        assertEquals(emptyList<String>(), contents.shown.value?.artwork)
        picture.complete(Unit)
        reading.join()
        assertEquals(listOf("art of read 1"), contents.shown.value?.artwork)
    }

    @Test
    fun `many changes at once are one more reading, not one each`() = runTest {
        val answer = CompletableDeferred<Unit>()
        next = { answer.await(); WidgetReading("read $reads", fresh = true) }
        repeat(6) { launch { contents.refresh() } }
        runCurrent()
        answer.complete(Unit)
        testScheduler.advanceUntilIdle()
        // The first one began before the others were asked for, so it may not
        // know of their changes; one more knows of them all.
        assertEquals(2, reads)
        assertEquals("read 2", state)
    }

    @Test
    fun `a change is read for once, whoever asks`() = runTest {
        contents.refresh()
        contents.catchUp()
        assertEquals(1, reads)
        // Reported by the write, then asked for by the tap and by the round.
        contents.changed()
        contents.catchUp()
        contents.catchUp()
        assertEquals(2, reads)
    }

    @Test
    fun `the list kept on the phone is there before the first answer, and never over one`() = runTest {
        contents.showKept()
        assertNull(contents.shown.value)
        kept = "yesterday's"
        contents.showKept()
        assertEquals("yesterday's", state)
        assertFalse(contents.isYounger(Duration.ofDays(1)))
        contents.refresh()
        contents.showKept()
        assertEquals("read 1", state)
    }

    @Test
    fun `a reading that was given up has answered nobody`() = runTest {
        val never = CompletableDeferred<Unit>()
        next = { if (reads == 1) never.await(); WidgetReading("read $reads", fresh = true) }
        val first = launch { contents.refresh() }
        runCurrent()
        val second = launch { contents.refresh() }
        runCurrent()
        first.cancel()
        second.join()
        assertEquals("read 2", state)
    }

    @Test
    fun `only an answer from the server counts as young`() = runTest {
        val age = Duration.ofMinutes(5)
        next = { WidgetReading("kept", fresh = false) }
        contents.refreshIfOlder(age)
        assertEquals("kept", state)
        assertFalse(contents.isYounger(age))

        next = { WidgetReading("new", fresh = true) }
        contents.refreshIfOlder(age)
        assertTrue(contents.isYounger(age))
        contents.refreshIfOlder(age)
        assertEquals(2, reads)

        now = now.plus(age)
        assertFalse(contents.isYounger(age))
        // The clock was set back: that does not make it young for ever.
        now = now.minus(Duration.ofDays(1))
        assertFalse(contents.isYounger(age))
    }

    @Test
    fun `signing out shows at once, and a list on its way does not come back`() = runTest {
        contents.refresh()
        val answer = CompletableDeferred<Unit>()
        next = { answer.await(); WidgetReading("the last person's", fresh = true) }
        val reading = launch { contents.refresh() }
        runCurrent()

        contents.signedOut()
        assertEquals("signed out", state)
        assertEquals(emptyList<String>(), contents.shown.value?.artwork)
        answer.complete(Unit)
        reading.join()
        assertEquals("signed out", state)

        // The token may live a moment longer than the screen that used it.
        contents.refresh()
        assertEquals("signed out", state)
        assertEquals(2, reads)
    }

    @Test
    fun `signing in again asks for the new list`() = runTest {
        assertFalse(contents.signedIn())
        contents.signedOut()
        assertTrue(contents.signedIn())
        assertFalse(contents.isYounger(Duration.ofMinutes(5)))
        contents.refresh()
        assertEquals("read 1", state)
    }
}
