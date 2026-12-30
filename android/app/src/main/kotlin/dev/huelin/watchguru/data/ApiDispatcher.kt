package dev.huelin.watchguru.data

import okhttp3.Dispatcher

/**
 * How many calls to the API run at the same time: more than any screen makes
 * at once. OkHttp's own limit is five for one server.
 *
 * With that, a screen of eight calls during an outage sent the last three
 * only after the first five had failed, so they were refused after that
 * renewal of the session and started another: two waits, one after the other,
 * before the screen could say what is wrong (#496). Calls that are refused
 * together share one renewal; see [SessionAuthenticator].
 */
const val API_CALLS_AT_ONCE = 16

fun apiDispatcher(): Dispatcher = Dispatcher().apply { maxRequestsPerHost = API_CALLS_AT_ONCE }
