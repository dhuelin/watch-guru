package dev.huelin.watchguru.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Posters and stills for the widgets (#281).
 *
 * Glance cannot draw a URL: an image reaches a widget as a decoded [Bitmap],
 * and every bitmap of one widget travels to the launcher in a single parcel
 * with a size limit. So each image is fetched through the app's own Coil
 * loader (and its disk cache, so a redraw costs no network), at the size it
 * is drawn and never larger, and a widget asks for a handful at most.
 *
 * A missing image is null and the widget draws a placeholder: a poster is
 * never worth failing a widget over.
 */
internal object WidgetArtwork {

    /** Poster beside a row, 2:3: the 52 dp medium poster at 3x. */
    const val POSTER_WIDTH = 156
    const val POSTER_HEIGHT = 234

    /** The still behind the small Up Next size, 16:9, cropped to its square. */
    const val STILL_WIDTH = 780
    const val STILL_HEIGHT = 439

    private const val TIMEOUT_MS = 5_000L
    private val TMDB_SIZE = Regex("""image\.tmdb\.org/t/p/[^/]+/""")

    /** TMDB's own smaller rendition, so the download is a few kilobytes. */
    internal fun sized(url: String, still: Boolean): String =
        TMDB_SIZE.replace(url, if (still) "image.tmdb.org/t/p/w780/" else "image.tmdb.org/t/p/w342/")

    /**
     * The larger TMDB rendition, or the URL as the server sent it when TMDB
     * does not serve that size for this image.
     */
    suspend fun load(context: Context, url: String?, still: Boolean = false): Bitmap? {
        if (url.isNullOrBlank()) return null
        return fetch(context, sized(url, still), still) ?: fetch(context, url, still)
    }

    private suspend fun fetch(context: Context, url: String, still: Boolean): Bitmap? =
        withTimeoutOrNull(TIMEOUT_MS) {
            val request = ImageRequest.Builder(context)
                .data(url)
                // A widget's bitmap is parcelled to the launcher; a hardware
                // bitmap cannot be.
                .allowHardware(false)
                // Exactly this size, never a larger copy from the memory cache
                // the app's screens fill: every byte counts against the parcel.
                .precision(Precision.EXACT)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .size(
                    if (still) STILL_WIDTH else POSTER_WIDTH,
                    if (still) STILL_HEIGHT else POSTER_HEIGHT,
                )
                .build()
            (context.imageLoader.execute(request) as? SuccessResult)?.drawable?.toBitmap()
        }

    /** Several posters side by side, keyed by URL; the ones that failed are absent. */
    suspend fun posters(context: Context, urls: List<String?>): Map<String, Bitmap> = coroutineScope {
        urls.filterNotNull().distinct()
            .map { url -> async { url to load(context, url) } }
            .awaitAll()
            .mapNotNull { (url, bitmap) -> bitmap?.let { url to it } }
            .toMap()
    }
}
