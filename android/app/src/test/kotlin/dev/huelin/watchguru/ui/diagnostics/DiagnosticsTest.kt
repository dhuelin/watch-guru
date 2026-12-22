package dev.huelin.watchguru.ui.diagnostics

import dev.huelin.watchguru.data.ApiLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The Diagnostics report (#323) and the support mail it goes out in. */
class DiagnosticsTest {

    private val english = mapOf(1 to "Server", 2 to "Reachable", 3 to "Yes")

    @Test
    fun reportIsEnglishAndListsRequests() {
        val groups = listOf(
            Diagnostics.Group(1, listOf(Diagnostics.Row(2, Diagnostics.Row.Value.Word(3)))),
            Diagnostics.Group(1, listOf(Diagnostics.Row(0, Diagnostics.Row.Value.Text("ok"), name = "Trakt"))),
        )
        val entry = ApiLog.Entry(Instant.EPOCH, "GET", "/api/v1/me", null, 12)
        val report = Diagnostics.report(groups, listOf(entry), { english.getValue(it) }, Instant.EPOCH)
        assertTrue(report, report.startsWith("Watch Guru diagnostics, 1970-01-01T00:00:00Z"))
        assertTrue(report, report.contains("## Server\nReachable: Yes"))
        assertTrue(report, report.contains("Trakt: ok"))
        assertTrue(report, report.endsWith("00:00:00 GET /api/v1/me no answer 12 ms"))
    }

    @Test
    fun mailEncodesEverything() {
        assertEquals(
            "mailto:support@moonwiselabs.com?subject=Hi%20%26%20bye&body=a%3Db%0Ac%C3%BC",
            Diagnostics.mailto("Hi & bye", "a=b\ncü"),
        )
    }
}
