package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** One short form for an episode's place everywhere (#347). */
class EpisodePlaceTest {

    @Test
    fun readsTheServersCode() {
        assertEquals(EpisodePlace(2, 5), EpisodePlace.parse("S02E05"))
        assertEquals(EpisodePlace(0, 1), EpisodePlace.parse("S00E01"))
        assertEquals(EpisodePlace(2, 4), EpisodePlace.parse("S2E4"))
        assertEquals(EpisodePlace(10, 112), EpisodePlace.parse("s10e112"))
    }

    @Test
    fun leavesAnyOtherShapeAlone() {
        listOf("", "S", "SE", "S02", "E05", "S02E", "SxE05", "2x05", "S-1E05", "S02E05 ").forEach {
            assertNull(it, EpisodePlace.parse(it))
        }
    }
}
