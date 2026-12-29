package dev.huelin.watchguru.ui.history

import dev.huelin.watchguru.api.models.StreamingServiceResponse
import dev.huelin.watchguru.api.models.WatchEventResponse
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.OffsetDateTime

/**
 * The editor's "Watched where" keeps the service already on the entry, even
 * when the user's country no longer lists it (#537).
 */
class ServiceChoicesTest {

    private val netflix = StreamingServiceResponse(id = 1, name = "Netflix", slug = "netflix", supportsSync = false)

    private fun event(serviceId: Long?, serviceName: String?) = WatchEventResponse(
        id = 9,
        primaryTitle = "Dark",
        rewatch = false,
        titleId = 3,
        watchedAt = OffsetDateTime.parse("2026-12-01T20:00:00Z"),
        streamingServiceId = serviceId,
        streamingServiceName = serviceName,
    )

    @Test
    fun `a service the list lacks is added first, by the name on the entry`() {
        val choices = servicesWithCurrent(event(42, "Hulu"), listOf(netflix))

        assertEquals(listOf(42L, 1L), choices.map { it.id })
        assertEquals("Hulu", choices.first().name)
    }

    @Test
    fun `a service already listed, or none at all, leaves the list as it is`() {
        assertEquals(listOf(netflix), servicesWithCurrent(event(1, "Netflix"), listOf(netflix)))
        assertEquals(listOf(netflix), servicesWithCurrent(event(null, null), listOf(netflix)))
    }
}
