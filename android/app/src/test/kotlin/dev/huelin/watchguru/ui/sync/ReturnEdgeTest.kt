package dev.huelin.watchguru.ui.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** When a connection counts as having come back (#412). */
class ReturnEdgeTest {

    @Test
    fun `only the step from no connection to a connection is a return`() {
        val edge = ReturnEdge(online = true)

        // What the system reports while a network is simply up: its signal,
        // its speed, whether it is metered. None of it is a return.
        assertEquals(false, edge.now(true))
        assertEquals(false, edge.now(true))

        assertEquals(false, edge.now(false))
        assertEquals(false, edge.now(false))
        assertEquals(true, edge.now(true))
        assertEquals(false, edge.now(true))
    }

    @Test
    fun `an app opened without a connection hears of the first one`() {
        val edge = ReturnEdge(online = false)

        assertEquals(true, edge.now(true))
    }

    @Test
    fun `a network that is attached but reaches nothing is not a return`() {
        // The hotel network before its sign-in page: reported, not usable.
        val edge = ReturnEdge(online = false)

        assertEquals(false, edge.now(false))
        assertEquals(true, edge.now(true))
    }
}
