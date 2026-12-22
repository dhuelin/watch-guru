package dev.huelin.watchguru.data

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The last API calls this device made, for the Diagnostics screen (#323).
 *
 * Method, path, status and duration only: never a header, a query string or a
 * body, and any path segment that could be a token (a shared list's link, a
 * webhook secret) is masked before it is stored. Kept in memory, so it is
 * gone when the process ends. iOS keeps the same log (APILog.swift).
 */
@Singleton
class ApiLog @Inject constructor() {

    data class Entry(
        val at: Instant,
        val method: String,
        val path: String,
        /** Null when no answer came back (offline, timed out). */
        val status: Int?,
        val milliseconds: Long,
    )

    private val entries = ArrayDeque<Entry>()

    /** Newest first. */
    fun recent(): List<Entry> = synchronized(entries) { entries.reversed() }

    fun record(entry: Entry) {
        synchronized(entries) {
            entries.addLast(entry)
            while (entries.size > CAPACITY) entries.removeFirst()
        }
    }

    companion object {
        const val CAPACITY = 50
        private const val MASK = "•••"
        private val MASK_AFTER = setOf("hooks", "webhooks", "webhook", "shared")

        /**
         * [path] with every segment that looks like a secret replaced: anything
         * of 16 or more characters that is not a plain word, and everything
         * after `hooks` or `shared`.
         */
        fun safePath(path: String): String {
            var masking = false
            return path.split("/").joinToString("/") { part ->
                val masked = when {
                    part.isEmpty() -> part
                    masking -> MASK
                    part.length >= 16 && !part.all { it.isLetter() || it == '-' || it == '_' } -> MASK
                    else -> part
                }
                if (part.lowercase() in MASK_AFTER) masking = true
                masked
            }
        }
    }
}

/** Feeds [ApiLog]. Changes no request and no answer. */
class ApiLogInterceptor(
    private val log: ApiLog,
    private val clock: () -> Long = System::nanoTime,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val at = Instant.now()
        val start = clock()
        fun record(status: Int?) = log.record(
            ApiLog.Entry(
                at = at,
                method = request.method,
                path = ApiLog.safePath(request.url.encodedPath),
                status = status,
                milliseconds = (clock() - start) / 1_000_000,
            ),
        )
        val response = try {
            chain.proceed(request)
        } catch (e: IOException) {
            record(null)
            throw e
        }
        record(response.code)
        return response
    }
}
