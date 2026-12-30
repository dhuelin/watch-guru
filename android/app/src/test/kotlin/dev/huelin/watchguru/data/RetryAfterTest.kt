package dev.huelin.watchguru.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

/** A batch of an import that meets a busy server is asked for again (#520). */
@OptIn(ExperimentalCoroutinesApi::class)
class RetryAfterTest {

    private fun refused(status: Int = 429, retryAfter: String? = "15"): Response<String> = Response.error(
        "".toResponseBody(),
        okhttp3.Response.Builder()
            .request(Request.Builder().url("https://example.invalid/").build())
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("refused")
            .apply { retryAfter?.let { header("Retry-After", it) } }
            .build(),
    )

    @Test
    fun waitsAsLongAsTheServerAsks() = runTest {
        var asked = 0
        val answer = whenNotBusy {
            when (++asked) {
                1 -> refused()
                2 -> refused(retryAfter = "40")
                else -> Response.success("matched")
            }
        }
        assertEquals("matched", answer.body())
        assertEquals(3, asked)
        assertEquals(55_000, currentTime)
    }

    @Test
    fun givesUpInTheEnd() = runTest {
        var asked = 0
        val answer = whenNotBusy(tries = 3) { asked++; refused() }
        assertEquals(429, answer.code())
        assertEquals(3, asked)
        assertEquals(30_000, currentTime)
    }

    @Test
    fun returnsWhatWaitingCannotHelp() = runTest {
        val answers = listOf(
            refused(retryAfter = null),
            refused(retryAfter = "Wed, 30 Dec 2026 10:00:00 GMT"),
            refused(retryAfter = "61"),
            refused(status = 404),
            refused(status = 503),
        )
        for (given in answers) {
            var asked = 0
            assertEquals(given, whenNotBusy { asked++; given })
            assertEquals(1, asked)
        }
        assertEquals(0, currentTime)
    }
}
