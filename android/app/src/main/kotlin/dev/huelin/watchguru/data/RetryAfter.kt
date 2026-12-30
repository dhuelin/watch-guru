package dev.huelin.watchguru.data

import kotlinx.coroutines.delay
import retrofit2.Response
import kotlin.time.Duration.Companion.seconds

/** The seconds a refusal asks to wait, or null if it names none. */
fun Response<*>.retryAfterSeconds(): Long? =
    headers()["Retry-After"]?.trim()?.toLongOrNull()?.takeIf { it > 0 }

/**
 * Makes a request again by itself when the server is only busy: a 429 that
 * says how long to wait (#520).
 *
 * For work the user has already waited for and would have to start over, with
 * its progress on the screen meanwhile. Any other answer is returned as it is,
 * and so is a 429 after [tries], or one that asks for more than [longest]
 * seconds: nobody watches a bar that long.
 */
suspend fun <T> whenNotBusy(tries: Int = 8, longest: Long = 60, block: suspend () -> Response<T>): Response<T> {
    repeat(tries - 1) {
        val response = block()
        val wait = if (response.code() == 429) response.retryAfterSeconds() else null
        if (wait == null || wait > longest) return response
        delay(wait.seconds)
    }
    return block()
}
