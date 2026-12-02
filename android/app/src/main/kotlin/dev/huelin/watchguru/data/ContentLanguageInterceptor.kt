package dev.huelin.watchguru.data

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * Asks the backend for the catalogue's text in the language this app is shown in.
 *
 * Titles, plot summaries and episode names come from the server, which keeps
 * them in English and overlays a translation where one exists. Sent as the
 * standard `Accept-Language`, on every call, because every screen shows some
 * of that text and a German library around an English episode list would be
 * the very mismatch this is here to fix.
 *
 * The language is the one the app's *own* strings resolved to, not the device's
 * first preference. A French phone runs this app in English, since there is no
 * French, and French plot summaries inside English screens would be the same
 * mismatch the other way round. [language] reads it from the resources, which
 * have already made exactly that choice.
 *
 * Read per request, like [DeviceRegionInterceptor], so switching the app's
 * language takes effect on the next call without rebuilding the client.
 */
class ContentLanguageInterceptor(
    private val language: () -> String,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(withLanguage(chain.request(), language()))

    companion object {
        const val HEADER = "Accept-Language"

        /** [request] asking for [language], or unchanged when there is no language to ask for. */
        fun withLanguage(request: Request, language: String): Request {
            val tag = language.trim()
            return if (tag.isEmpty()) request else request.newBuilder().header(HEADER, tag).build()
        }
    }
}
