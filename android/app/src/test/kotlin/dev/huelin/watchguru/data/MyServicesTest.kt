package dev.huelin.watchguru.data

import dev.huelin.watchguru.api.models.StreamingServiceResponse
import dev.huelin.watchguru.data.offline.InMemoryFileStore
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The services the user says they pay for, and the three things that must hold
 * about where they are kept: it survives a restart, a damaged file does not
 * take a screen down with it, and signing out leaves nothing behind.
 */
class MyServicesTest {

    private val json = Json

    private fun services(store: InMemoryFileStore) = MyServices(store, json)

    @Test
    fun `a selection survives a new instance`() {
        // Two instances over one store is what a restart looks like from here:
        // the second reads what the first wrote, through the same file.
        val store = InMemoryFileStore()
        services(store).save(setOf(3L, 1L))

        assertEquals(setOf(1L, 3L), services(store).selected.value)
    }

    @Test
    fun `nothing chosen reads as an empty set, not an error`() {
        assertEquals(emptySet<Long>(), services(InMemoryFileStore()).selected.value)
    }

    @Test
    fun `a file that cannot be parsed reads as no selection`() {
        // The worst case is an ordering the user sets again. Throwing here
        // would take down "Where to watch", which is far worse than a list in
        // the wrong order.
        val store = InMemoryFileStore()
        store.write("my-services.json", "not json")

        assertEquals(emptySet<Long>(), services(store).selected.value)
    }

    @Test
    fun `clearing removes the file, not just the value in memory`() {
        val store = InMemoryFileStore()
        val subject = services(store)
        subject.save(setOf(5L))

        subject.clear()

        assertEquals(emptySet<Long>(), subject.selected.value)
        // And a fresh instance agrees, which is the part that matters on a
        // shared device: the next user must not inherit this.
        assertEquals(emptySet<Long>(), services(store).selected.value)
    }

    @Test
    fun `the flow reports a change without a reload`() {
        // What makes an open title screen re-order the moment the picker is
        // closed, rather than on its next load.
        val subject = services(InMemoryFileStore())

        subject.save(setOf(2L))

        assertEquals(setOf(2L), subject.selected.value)
    }

    @Test
    fun `saving an empty set is a selection, not a clear`() {
        // Un-ticking the last service writes [], and reading it back must stay
        // empty rather than falling through to "no file, so no opinion".
        val store = InMemoryFileStore()
        services(store).save(setOf(1L))
        services(store).save(emptySet())

        assertEquals(emptySet<Long>(), services(store).selected.value)
        assertEquals("[]", store.read("my-services.json"))
    }

    @Test
    fun `connections are not offered as services, so Plex is not listed twice`() {
        fun service(id: Long, slug: String, name: String) =
            StreamingServiceResponse(id = id, name = name, slug = slug, supportsSync = false)
        val all = listOf(
            service(1, "netflix", "Netflix"),
            service(2, "plex", "Plex"),
            service(3, "plex-account", "Plex"),
            service(4, "jellyfin", "Jellyfin"),
            service(5, "emby", "Emby"),
            service(6, "trakt", "Trakt"),
            service(7, "apple-tv-plus", "Apple TV Plus"),
        )

        // In the server's order, which is most popular first (#537).
        assertEquals(listOf("Netflix", "Apple TV Plus"), pickableServices(all).map { it.name })
    }

    private fun named(names: List<String>) = names.mapIndexed { index, name ->
        StreamingServiceResponse(id = index + 1L, name = name, slug = name.lowercase(), supportsSync = false)
    }

    @Test
    fun `the most popular services head a long list, and a short list has no head`() {
        val long = named((1..30).map { "Service $it" })
        val short = named((1..20).map { "Service $it" })

        assertEquals((1..10).map { "Service $it" }, popularServices(long).map { it.name })
        assertEquals(emptyList<String>(), popularServices(short).map { it.name })
    }

    @Test
    fun `all services go A to Z whatever the case`() {
        val services = named(listOf("Netflix", "arte", "Disney Plus", "ARD Mediathek"))

        assertEquals(
            listOf("ARD Mediathek", "arte", "Disney Plus", "Netflix"),
            alphabeticalServices(services).map { it.name },
        )
    }

    @Test
    fun `search ignores case and accents, and an empty search keeps everything`() {
        val services = named(listOf("Disney Plus", "Canal+ Séries", "ARD Mediathek", "Netflix"))

        assertEquals(listOf("Disney Plus"), matchingServices(services, "disney").map { it.name })
        assertEquals(listOf("Canal+ Séries"), matchingServices(services, "series").map { it.name })
        assertEquals(listOf("ARD Mediathek"), matchingServices(services, "  ard ").map { it.name })
        assertEquals(4, matchingServices(services, " ").size)
    }

    @Test
    fun `plus and + are the same to search, as TMDB writes both`() {
        val services = named(listOf("Disney Plus", "AMC+", "Netflix"))

        assertEquals(listOf("Disney Plus"), matchingServices(services, "disney+").map { it.name })
        assertEquals(listOf("AMC+"), matchingServices(services, "amc plus").map { it.name })
    }

    @Test
    fun `a chosen service the country's list lacks is still shown, once`() {
        val listed = named(listOf("Netflix", "Disney Plus"))
        val channel = StreamingServiceResponse(id = 40, name = "Shudder Amazon Channel", slug = "shudder", supportsSync = false)
        val every = listed + channel

        assertEquals(listOf(1L, 2L, 40L), servicesWithChosen(listed, setOf(1L, 40L), every).map { it.id })
        assertEquals(listOf(1L, 2L), servicesWithChosen(listed, setOf(1L), every).map { it.id })
    }
}
