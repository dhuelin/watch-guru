package dev.huelin.watchguru.data

import dev.huelin.watchguru.data.offline.InMemoryFileStore
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** The last searches on this device (#461), as RecentSearchesTests on iOS. */
class RecentSearchesTest {

    private val store = InMemoryFileStore()

    private fun recents() = RecentSearches(store, Json)

    @Test
    fun `the newest is first and survives a restart`() {
        recents().apply { add("Dune"); add("  Severance ") }

        assertEquals(listOf("Severance", "Dune"), recents().searches.value)
    }

    @Test
    fun `a search made again moves up instead of being listed twice`() {
        val recents = recents().apply { add("dune"); add("Severance"); add("Dune") }

        assertEquals(listOf("Dune", "Severance"), recents.searches.value)
    }

    @Test
    fun `the last eight are kept, and nothing too short to search for`() {
        val recents = recents()
        (1..10).forEach { recents.add("Search $it") }
        recents.add("a")
        recents.add("   ")

        assertEquals((10 downTo 3).map { "Search $it" }, recents.searches.value)
    }

    @Test
    fun `clearing leaves nothing behind`() {
        recents().apply { add("Dune"); clear() }

        assertEquals(emptyList<String>(), recents().searches.value)
    }

    @Test
    fun `a damaged file is no recent searches`() {
        store.write("recent-searches.json", "{nonsense")

        assertEquals(emptyList<String>(), recents().searches.value)
    }
}
