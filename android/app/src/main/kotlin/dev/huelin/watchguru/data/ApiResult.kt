package dev.huelin.watchguru.data

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The outcome of a call to the backend.
 *
 * Deliberately not Kotlin's [Result]: the failure cases here are things the UI
 * shows differently, and collapsing them into a single Throwable pushes the
 * "what do we tell the user" decision into every screen. The distinction that
 * matters most is [Failure.Offline] versus [Failure.Upstream] -- the backend
 * degrades to stale catalogue data when TMDB is down, so "the catalogue is
 * unavailable" and "you have no connection" are genuinely different messages
 * and only one of them means the user's own library is unreachable.
 */
sealed interface ApiResult<out T> {

    data class Success<T>(val value: T) : ApiResult<T>

    sealed interface Failure : ApiResult<Nothing> {

        /** No usable network. Reads may still be served from cache. */
        data object Offline : Failure

        /** The token is missing, expired or rejected. Re-authenticate. */
        data object Unauthorised : Failure

        /** The thing asked for does not exist, or does not belong to this user. */
        data object NotFound : Failure

        /**
         * The backend reached us but could not reach TMDB. The user's own
         * library, progress and history are unaffected.
         */
        data object Upstream : Failure

        /**
         * Anything else, including malformed responses.
         *
         * @param unreadable the server answered with success and the app could
         *   not read the answer. For a change that was sent this means it
         *   arrived: the offline queue counts it as sent instead of sending it
         *   again to the same end (#412).
         * @param retryAfter the seconds the server asks to wait before the
         *   same request can succeed; read only where a screen says so.
         */
        data class Unexpected(
            val status: Int?,
            val message: String?,
            val unreadable: Boolean = false,
            val retryAfter: Long? = null,
        ) : Failure
    }
}

inline fun <T, R> ApiResult<T>.map(transform: (T) -> R): ApiResult<R> = when (this) {
    is ApiResult.Success -> ApiResult.Success(transform(value))
    is ApiResult.Failure -> this
}

fun <T> ApiResult<T>.valueOrNull(): T? = (this as? ApiResult.Success)?.value

/**
 * Runs one call and turns everything it can do into an [ApiResult].
 *
 * Shared by every repository rather than reimplemented per repository: two
 * copies of this mapping would eventually disagree about which status is a
 * failure the user should see, and the screens would show two different things
 * for the same server response.
 *
 * A 204 with no body is a success carrying [Unit]; Retrofit gives null for the
 * body there, which is why null is not treated as a failure for [Unit] results.
 *
 * Does not switch dispatchers -- the caller decides where the work runs.
 */
suspend fun <T> apiCall(block: suspend () -> retrofit2.Response<T>): ApiResult<T> =
    try {
        val response = block()
        if (response.isSuccessful) {
            @Suppress("UNCHECKED_CAST")
            ApiResult.Success(response.body() ?: Unit as T)
        } else {
            val status = response.code()
            // 502/503 are TMDB being down, which the backend already handles.
            if (status >= 500 && status != 502 && status != 503) {
                ApiFailureReporter.report("api.server", status)
            }
            val wait = response.headers()["Retry-After"]?.toLongOrNull()
            if (status == 503 && wait != null) {
                // Our own server, busy with something else, which says when to
                // ask again; a catalogue that is down does not (#500).
                ApiResult.Failure.Unexpected(status, response.message(), retryAfter = wait)
            } else {
                failureFor(status, response.message())
            }
        }
    } catch (e: kotlinx.serialization.SerializationException) {
        // The API and the app disagree about a response's shape. Retrofit
        // only decodes the body of a successful response, so the server has
        // done what was asked. (A request this app could not write fails the
        // same way before it is sent; the generated models leave no room for
        // that, and it could never be sent on a later try either.)
        ApiFailureReporter.report("api.decoding", 0)
        ApiResult.Failure.Unexpected(null, e.message, unreadable = true)
    } catch (e: java.io.IOException) {
        failureOf(e)
    } catch (e: kotlinx.coroutines.CancellationException) {
        // Whoever asked has gone: no failure, and nobody to tell.
        throw e
    } catch (e: Exception) {
        ApiResult.Failure.Unexpected(null, e.message)
    }

/**
 * What a call that never got an answer failed as.
 *
 * No route to host, DNS failure, timeout: all "offline" as far as the user is
 * concerned. The exception is a call whose session could not be renewed
 * ([SessionRenewalUnavailable]): that one failed as whatever stopped the
 * renewal, which may be a server error rather than the connection.
 */
fun failureOf(e: java.io.IOException): ApiResult.Failure =
    (e as? SessionRenewalUnavailable)?.failure ?: ApiResult.Failure.Offline

/**
 * Where [apiCall] reports answers that should never happen (#326): a server
 * error or a response the app could not read. Set once by
 * WatchGuruApplication to CrashReporting; nothing is reported before that, or
 * in tests.
 */
object ApiFailureReporter {
    @Volatile var sink: ((kind: String, status: Int) -> Unit)? = null

    fun report(kind: String, status: Int) {
        sink?.invoke(kind, status)
    }
}

private fun failureFor(status: Int, message: String?): ApiResult.Failure = when (status) {
    401, 403 -> ApiResult.Failure.Unauthorised
    404 -> ApiResult.Failure.NotFound
    // The backend reports an unreachable or unconfigured TMDB as 502/503. It
    // keeps serving the user's own data, so this must not read as a total
    // outage.
    502, 503 -> ApiResult.Failure.Upstream
    else -> ApiResult.Failure.Unexpected(status, message)
}

/** How long a first load waits before each quiet retry (#298). */
val FIRST_LOAD_RETRY_DELAYS_MS = listOf(1_000L, 3_000L)

/**
 * A screen's first load, tried again quietly before it gives up (#298).
 *
 * Only for a first load, when there is nothing on screen to keep. At launch one
 * failure is often passing (the session being renewed alongside other calls,
 * the server just started), and an error page with Retry as the first thing a
 * user sees is worse than the skeleton for a few seconds more. Offline is not
 * retried (the cache already answered what it could), nor a refused session
 * or a missing item.
 */
suspend fun <T> retryingFirstLoad(
    delaysMs: List<Long> = FIRST_LOAD_RETRY_DELAYS_MS,
    block: suspend () -> ApiResult<T>,
): ApiResult<T> {
    var result = block()
    for (delayMs in delaysMs) {
        // Only what may pass: an unexpected answer or an unreachable catalogue.
        // Offline, a refused session or a missing item would fail again.
        if (result !is ApiResult.Failure.Unexpected && result !is ApiResult.Failure.Upstream) return result
        delay(delayMs)
        result = block()
    }
    return result
}

/** How long a first load may take before the list shows as it was last seen (#439). */
const val KEPT_COPY_AFTER_MS = 5_000L

/**
 * Runs [load], and hands [show] the copy from last time if it takes longer than [patience] (#439).
 *
 * For a first load, when there is nothing on screen to keep. A connection that is slow rather than
 * gone answers late or not at all, and the copy on the phone is worth more meanwhile than a skeleton
 * for half a minute. The answer replaces it when it comes.
 *
 * @param kept the copy, or null when there is none worth showing
 */
suspend fun <T : Any, R> withKeptCopyMeanwhile(
    kept: suspend () -> T?,
    show: (T) -> Unit,
    patience: Long = KEPT_COPY_AFTER_MS,
    load: suspend () -> R,
): R = coroutineScope {
    val meanwhile = launch {
        delay(patience)
        kept()?.let(show)
    }
    try {
        load()
    } finally {
        meanwhile.cancel()
    }
}
