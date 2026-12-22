package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureTipsTest {

    private val saved = mutableMapOf<String, Long>()
    private val logged = mutableListOf<UsageEvent>()
    private var clock = 1_000_000L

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
    )

    @Test
    fun `shows from the third visit and keeps showing until closed`() {
        assertFalse(tips.visit(UsageEvent.Tip.LIBRARY))
        assertFalse(tips.visit(UsageEvent.Tip.LIBRARY))
        assertTrue(tips.visit(UsageEvent.Tip.LIBRARY))
        assertTrue(tips.visit(UsageEvent.Tip.LIBRARY))
        assertEquals(listOf(UsageEvent.tipShown(UsageEvent.Tip.LIBRARY)), logged)

        tips.close(UsageEvent.Tip.LIBRARY)
        assertFalse(tips.visit(UsageEvent.Tip.LIBRARY))
        assertEquals(UsageEvent.tipClosed(UsageEvent.Tip.LIBRARY, UsageEvent.TipOutcome.CLOSED), logged.last())
    }

    @Test
    fun `using the gesture first means the tip never shows and nothing is counted`() {
        tips.visit(UsageEvent.Tip.EPISODES)
        tips.used(UsageEvent.Tip.EPISODES)
        repeat(5) { assertFalse(tips.visit(UsageEvent.Tip.EPISODES)) }
        assertTrue(logged.isEmpty())
    }

    @Test
    fun `using the gesture while the tip shows counts as used, once`() {
        repeat(3) { tips.visit(UsageEvent.Tip.EPISODES) }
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
        repeat(3) { tips.visit(UsageEvent.Tip.LIBRARY) }
        tips.close(UsageEvent.Tip.LIBRARY)
        repeat(3) { assertFalse(tips.visit(UsageEvent.Tip.EPISODES)) }
        clock += GestureTips.DAY_MS
        assertTrue(tips.visit(UsageEvent.Tip.EPISODES))
    }
}
