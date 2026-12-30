package dev.huelin.watchguru.ui.share

import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import dev.huelin.watchguru.data.UsageEvent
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
enum class ShareCardKind(
    val analyticsType: UsageEvent.CardType,
    /** Where the link stood, one of the sources website/src/get.js counts (#428). */
    private val source: String,
) {
    STATS(UsageEvent.CardType.STATS, "card_stats"),
    FAVOURITES(UsageEvent.CardType.FAVOURITES, "card_favourites"),
    LOG(UsageEvent.CardType.LOG, "card_log"),
    MONTHLY_WRAP(UsageEvent.CardType.MONTHLY_WRAP, "card_wrap");

    /** Where to get the app, after the card's text (#301): one link for any phone, counted. */
    val appLink: String get() = "https://$APP_ADDRESS?src=$source"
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

    /** Last month in one card (#257): hours, counts and the most watched. */
    data class MonthlyWrap(
        val heading: String,
        val hero: String,
        val detail: String,
        val topHeading: String,
        val titles: List<Poster>,
    ) : ShareCard {
        override val kind get() = ShareCardKind.MONTHLY_WRAP
    }

    /** One viewing, or a season or series watched to its end. Never the note: the log sheet promises it stays private. */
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
    private val lifecycle: Lifecycle,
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
                    putExtra(Intent.EXTRA_TEXT, "$message ${card.kind.appLink}")
                    // The chooser previews the image from the clip, and the
                    // grant reaches whichever app is picked.
                    clipData = ClipData.newRawUri(null, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                // Not when the person left during the poster fetch: Android
                // blocks a start from the background, and they moved on.
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                // Counted by the receiver once a target is picked, as iOS
                // counts it: a cancelled sheet is not a share.
                val chosen = PendingIntent.getBroadcast(
                    context,
                    card.kind.ordinal,
                    Intent(context, ShareCardChosenReceiver::class.java)
                        .putExtra(ShareCardChosenReceiver.EXTRA_KIND, card.kind.analyticsType.name),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                context.startActivity(
                    Intent.createChooser(send, context.getString(R.string.share_card_chooser), chosen.intentSender)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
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
        // A new name each time, so an app still reading a recent card (a mail
        // draft) keeps it; cards over an hour old go, so the cache never grows.
        val hourAgo = System.currentTimeMillis() - 60 * 60 * 1000L
        directory.listFiles()?.filter { it.lastModified() < hourAgo }?.forEach { it.delete() }
        val file = File(directory, "watch-guru-${card.kind.analyticsType.value}-${System.currentTimeMillis()}.png")
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.sharecards", file)
    }

    /** Side by side, each given five seconds: initials beat a share sheet that never opens. */
    private suspend fun posters(card: ShareCard): Map<String, Bitmap> {
        val wanted = when (card) {
            is ShareCard.Favourites -> card.titles.mapNotNull { it.url }
            is ShareCard.Log -> listOfNotNull(card.poster.url)
            is ShareCard.MonthlyWrap -> card.titles.mapNotNull { it.url }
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
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return remember(context, scope, lifecycle) { ShareCardSharer(context, scope, lifecycle) }
}

/**
 * Told by the share sheet which app was picked; counts `share_card` (or, for
 * a link, `share`) then. Not exported: only the PendingIntent this app made
 * can reach it.
 */
class ShareCardChosenReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = intent.getStringExtra(EXTRA_KIND)
            ?.let { name -> UsageEvent.CardType.entries.firstOrNull { it.name == name } }
            ?.let(UsageEvent::shareCard)
            ?: intent.getStringExtra(EXTRA_CONTENT)
                ?.let { name -> UsageEvent.ShareContent.entries.firstOrNull { it.name == name } }
                ?.let(UsageEvent::share)
            ?: return
        EntryPointAccessors.fromApplication(context.applicationContext, ShareCardDependencies::class.java)
            .analytics()
            .log(event)
    }

    internal companion object {
        const val EXTRA_KIND = "dev.huelin.watchguru.share_card_kind"
        const val EXTRA_CONTENT = "dev.huelin.watchguru.share_content"
    }
}

/**
 * The share sheet for a link, counting a `share` once a target is picked,
 * as share cards are counted: a cancelled sheet is not a share.
 */
internal fun countedShareChooser(context: Context, send: Intent, content: UsageEvent.ShareContent): Intent {
    val chosen = PendingIntent.getBroadcast(
        context,
        // Clear of the share cards' request codes, which are their kinds' ordinals.
        100 + content.ordinal,
        Intent(context, ShareCardChosenReceiver::class.java)
            .putExtra(ShareCardChosenReceiver.EXTRA_CONTENT, content.name),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return Intent.createChooser(send, null, chosen.intentSender)
}

/** Its own class, so no library's FileProvider entry can collide with it in the manifest. */
class ShareCardFileProvider : FileProvider()

/**
 * Where to get the app, as drawn on every card and short enough to type: the
 * website sends each phone to its store (website/src/get.js).
 */
internal const val APP_ADDRESS = "watchguru.moonwiselabs.com/get"
