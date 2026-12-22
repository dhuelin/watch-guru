package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureTipsTest {

    private val saved = mutableMapOf<String, Long>()
    private val logged = mutableListOf<UsageEvent>()
    private var clock = 1_000_000L
    private var day = 20_000L

    private val tips = GestureTips(
        storage = object : GestureTips.Storage {
            override fun get(key: String) = saved[key] ?: 0L

            override fun put(key: String, value: Long) {
                saved[key] = value
            }
        },
        usage = object : UsageReporter by UsageReporter.NONE {
            override fun log(event: UsageEvent) {
                logged += event
            }
        },
        now = { clock },
        today = { day },
    )

    /** A visit on the next day. */
    private fun visitTomorrow(tip: UsageEvent.Tip): Boolean {
        day += 1
        clock += GestureTips.DAY_MS
        return tips.visit(tip)
    }

    @Test
    fun `shows from the third day and keeps showing until closed`() {
        assertFalse(visitTomorrow(UsageEvent.Tip.LIBRARY))
        assertFalse(visitTomorrow(UsageEvent.Tip.LIBRARY))
        assertTrue(visitTomorrow(UsageEvent.Tip.LIBRARY))
        assertTrue(tips.visit(UsageEvent.Tip.LIBRARY))
        assertTrue(logged.isEmpty())

        tips.shown(UsageEvent.Tip.LIBRARY)
        tips.shown(UsageEvent.Tip.LIBRARY)
        assertEquals(listOf(UsageEvent.tipShown(UsageEvent.Tip.LIBRARY)), logged)

        tips.close(UsageEvent.Tip.LIBRARY)
        assertFalse(visitTomorrow(UsageEvent.Tip.LIBRARY))
        assertEquals(UsageEvent.tipClosed(UsageEvent.Tip.LIBRARY, UsageEvent.TipOutcome.CLOSED), logged.last())
    }

    @Test
    fun `many visits on one day count once`() {
        repeat(10) { tips.visit(UsageEvent.Tip.LIBRARY) }
        assertFalse(visitTomorrow(UsageEvent.Tip.LIBRARY))
        assertTrue(visitTomorrow(UsageEvent.Tip.LIBRARY))
    }

    @Test
    fun `using the gesture first means the tip never shows and nothing is counted`() {
        visitTomorrow(UsageEvent.Tip.EPISODES)
        tips.used(UsageEvent.Tip.EPISODES)
        repeat(5) { assertFalse(visitTomorrow(UsageEvent.Tip.EPISODES)) }
        assertTrue(logged.isEmpty())
    }

    @Test
    fun `a tip that never reached the screen counts nothing when closed`() {
        repeat(3) { visitTomorrow(UsageEvent.Tip.EPISODES) }
        tips.used(UsageEvent.Tip.EPISODES)
        assertTrue(logged.isEmpty())
    }

    @Test
    fun `using the gesture while the tip shows counts as used, once`() {
        repeat(3) { visitTomorrow(UsageEvent.Tip.EPISODES) }
        tips.shown(UsageEvent.Tip.EPISODES)
        tips.used(UsageEvent.Tip.EPISODES)
        tips.used(UsageEvent.Tip.EPISODES)
        tips.close(UsageEvent.Tip.EPISODES)
        assertEquals(
            listOf(
                UsageEvent.tipShown(UsageEvent.Tip.EPISODES),
                UsageEvent.tipClosed(UsageEvent.Tip.EPISODES, UsageEvent.TipOutcome.USED),
            ),
            logged,
        )
    }

    @Test
    fun `a second tip waits a day after the first`() {
        repeat(2) { visitTomorrow(UsageEvent.Tip.EPISODES) }
        assertFalse(visitTomorrow(UsageEvent.Tip.LIBRARY))
        repeat(2) { visitTomorrow(UsageEvent.Tip.LIBRARY) }
        // Library showed today; the episodes tip, due as well, waits.
        assertTrue(tips.visit(UsageEvent.Tip.LIBRARY))
        clock += 1
        assertFalse(tips.visit(UsageEvent.Tip.EPISODES))
        assertTrue(visitTomorrow(UsageEvent.Tip.EPISODES))
    }
}
