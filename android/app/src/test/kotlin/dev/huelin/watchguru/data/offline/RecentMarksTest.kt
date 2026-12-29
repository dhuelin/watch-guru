package dev.huelin.watchguru.data.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * The marks the server took a moment ago (#412): what a list made before
 * them still offers, and what a second tap on it is sent as.
 */
class RecentMarksTest {

    private var now = Instant.parse("2026-01-01T12:00:00Z")
    private val recent = RecentMarks { now }

    /** A card of Up Next: the series and the episode it offers. */
    private data class Card(val titleId: Long, val episodeId: Long)

    private fun shown(moment: Long, vararg cards: Card) =
        recent.without(moment, cards.toList(), Card::titleId, Card::episodeId)

    private fun mark(episodeId: Long, titleId: Long = 9, ref: String = "a") {
        val mutation = PendingMutation.MarkEpisodeWatched(0, episodeId, titleId, now.epochSecond, ref)
        recent.accepted(mutation.watched, RecentMarks.Viewing(ref, now))
    }

    @Test
    fun `a list asked for before a mark was accepted does not offer its episode`() {
        val asked = recent.moment()
        mark(episodeId = 5)

        assertEquals(listOf(Card(8, 81)), shown(asked, Card(9, 5), Card(8, 81)))
    }

    @Test
    fun `a list asked for after the mark is the server's word`() {
        mark(episodeId = 5)
        val asked = recent.moment()

        // The viewing was taken back on another screen, say: the server
        // offers the episode again, and it is right.
        assertEquals(listOf(Card(9, 5)), shown(asked, Card(9, 5)))
    }

    @Test
    fun `a list that already moved on keeps its card`() {
        val asked = recent.moment()
        mark(episodeId = 5)

        // Made after the mark after all: it offers the next episode.
        assertEquals(listOf(Card(9, 6)), shown(asked, Card(9, 6)))
    }

    @Test
    fun `a catch-up or a season hides the series whatever its card offers`() {
        val asked = recent.moment()
        recent.accepted(PendingMutation.MarkWatchedUpTo(0, episodeId = 5, titleId = 9).watched)
        recent.accepted(PendingMutation.MarkSeasonWatched(0, titleId = 7, seasonNumber = 2).watched)

        assertEquals(listOf(Card(8, 81)), shown(asked, Card(9, 1), Card(7, 71), Card(8, 81)))
    }

    @Test
    fun `an episode tapped again a moment later is the same viewing`() {
        mark(episodeId = 5, ref = "a")
        now = now.plusSeconds(20)

        assertEquals(RecentMarks.Viewing("a", Instant.parse("2026-01-01T12:00:00Z")), recent.viewingOf(5))
        assertNull(recent.viewingOf(6))
    }

    @Test
    fun `an episode unmarked since is a viewing of its own`() {
        mark(episodeId = 5)

        recent.forget(5)

        assertNull(recent.viewingOf(5))
    }

    @Test
    fun `a mark is not remembered for long`() {
        // After this every list in hand was asked for after the mark, and a
        // second mark of the episode is a rewatch, as it should be.
        val asked = recent.moment()
        mark(episodeId = 5)
        now = now.plus(RecentMarks.KEPT_FOR).plusSeconds(1)

        assertNull(recent.viewingOf(5))
        assertEquals(listOf(Card(9, 5)), shown(asked, Card(9, 5)))
    }

    @Test
    fun `within its time a mark is still remembered`() {
        val asked = recent.moment()
        mark(episodeId = 5)
        now = now.plus(RecentMarks.KEPT_FOR).minus(Duration.ofSeconds(1))

        assertEquals("a", recent.viewingOf(5)?.clientRef)
        assertEquals(emptyList<Card>(), shown(asked, Card(9, 5)))
    }

    @Test
    fun `signing out forgets them all`() {
        val asked = recent.moment()
        mark(episodeId = 5)

        recent.clear()

        assertNull(recent.viewingOf(5))
        assertEquals(listOf(Card(9, 5)), shown(asked, Card(9, 5)))
    }
}
