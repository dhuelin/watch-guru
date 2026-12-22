package dev.huelin.watchguru.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** Diagnostics' request log (#323): what it keeps and what it masks. */
class ApiLogTest {

    @Test
    fun keepsIdsAndWords() {
        assertEquals("/api/v1/titles/12345/seasons", ApiLog.safePath("/api/v1/titles/12345/seasons"))
    }

    @Test
    fun masksTokens() {
        assertEquals("/api/v1/lists/shared/•••", ApiLog.safePath("/api/v1/lists/shared/AbCdEf123456"))
        assertEquals("/hooks/•••/•••", ApiLog.safePath("/hooks/plex/s3cr3t"))
        assertEquals("/api/v1/things/•••", ApiLog.safePath("/api/v1/things/a1b2c3d4e5f6a7b8c9"))
    }

    @Test
    fun keepsTheLastFifty() {
        val log = ApiLog()
        repeat(60) { index ->
            log.record(ApiLog.Entry(Instant.ofEpochSecond(index.toLong()), "GET", "/api/v1/me", 200, 5))
        }
        val recent = log.recent()
        assertEquals(ApiLog.CAPACITY, recent.size)
        assertEquals(Instant.ofEpochSecond(59), recent.first().at)
    }
}
