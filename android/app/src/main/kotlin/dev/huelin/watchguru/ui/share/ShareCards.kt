package dev.huelin.watchguru.ui.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.Analytics
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Which card was shared, for the `share_card` event. Never which title or whose profile. */
enum class ShareCardKind(val analyticsName: String) {
    STATS("stats"),
    FAVOURITES("favourites"),
    LOG("log"),
}

/**
 * What a share card shows (#257), every string already in the person's
 * language, so the painter needs no resources but the logo.
 */
sealed interface ShareCard {
    val kind: ShareCardKind

    data class Poster(val title: String, val url: String?)

    data class Stats(
        val label: String,
        val hero: String,
        val days: String?,
        val detail: String,
        val streak: String?,
        val genresHeading: String,
        val genres: List<String>,
    ) : ShareCard {
        override val kind get() = ShareCardKind.STATS
    }

    data class Favourites(val heading: String, val titles: List<Poster>) : ShareCard {
        override val kind get() = ShareCardKind.FAVOURITES
    }

    /** One viewing. Never the note: the log sheet promises it stays private. */
    data class Log(
        val watched: String,
        val headline: String,
        val subtitle: String?,
        val rating: Int?,
        val mood: String?,
        val poster: Poster,
    ) : ShareCard {
        override val kind get() = ShareCardKind.LOG
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ShareCardDependencies {
    fun analytics(): Analytics
}

/**
 * Shares cards through the system share sheet: posters fetched, the card
 * drawn off the main thread, saved as a PNG in the cache and handed over
 * with a content URI. [busy] while that runs, so a second tap waits.
 */
@Stable
class ShareCardSharer internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var busy by mutableStateOf(false)
        private set

    fun share(card: ShareCard, message: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val uri = withContext(Dispatchers.IO) { render(card) }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, message)
                    // The chooser previews the image from the clip, and the
                    // grant reaches whichever app is picked.
                    clipData = ClipData.newRawUri(null, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(send, context.getString(R.string.share_card_chooser))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
                EntryPointAccessors.fromApplication(context.applicationContext, ShareCardDependencies::class.java)
                    .analytics()
                    .sharedCard(card.kind.analyticsName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, R.string.share_card_failed, Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }

    private suspend fun render(card: ShareCard): android.net.Uri {
        val posters = posters(card)
        val bitmap = withContext(Dispatchers.Default) { ShareCardPainter(context).draw(card, posters) }
        val directory = File(context.cacheDir, DIRECTORY).apply { mkdirs() }
        // One file per kind, overwritten each time: the cache never grows.
        val file = File(directory, "watch-guru-${card.kind.analyticsName}.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return FileProvider.getUriForFile(context, "${context.packageName}.sharecards", file)
    }

    /** Side by side, each given five seconds: initials beat a share sheet that never opens. */
    private suspend fun posters(card: ShareCard): Map<String, Bitmap> {
        val wanted = when (card) {
            is ShareCard.Favourites -> card.titles.mapNotNull { it.url }
            is ShareCard.Log -> listOfNotNull(card.poster.url)
            is ShareCard.Stats -> emptyList()
        }.distinct()
        return coroutineScope {
            wanted.map { url -> async { url to poster(url) } }.awaitAll()
        }.mapNotNull { (url, bitmap) -> bitmap?.let { url to it } }.toMap()
    }

    private suspend fun poster(url: String): Bitmap? = withTimeoutOrNull(POSTER_TIMEOUT_MS) {
        val request = ImageRequest.Builder(context)
            .data(sized(url))
            .allowHardware(false)
            .size(500, 750)
            .build()
        (context.imageLoader.execute(request) as? SuccessResult)?.drawable?.toBitmap()
    }

    internal companion object {
        private const val DIRECTORY = "share_cards"
        private const val POSTER_TIMEOUT_MS = 5_000L
        private val TMDB_SIZE = Regex("""image\.tmdb\.org/t/p/[^/]+/""")

        /** TMDB posters at w500: sharp enough for the card, a fraction of the original. */
        fun sized(url: String): String = TMDB_SIZE.replace(url, "image.tmdb.org/t/p/w500/")
    }
}

@Composable
fun rememberShareCardSharer(): ShareCardSharer {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) { ShareCardSharer(context, scope) }
}
