package dev.huelin.watchguru.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.OfflineRepository.Written
import dev.huelin.watchguru.data.ProfileEvents
import dev.huelin.watchguru.data.TokenStore
import dev.huelin.watchguru.data.UsageEvent
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** The images of the Up Next widget, by their URL. */
internal class UpNextArtwork(val posters: Map<String, Bitmap>, val stills: Map<String, Bitmap>) {
    companion object {
        val NONE = UpNextArtwork(emptyMap(), emptyMap())
    }
}

/**
 * The home screen widgets' content and everything that keeps it right (#417).
 *
 * A widget is seen without the app, so nothing about it may rest on the app
 * being opened. It is read again after every change made on this phone, after
 * a sync that brought something in, when the app comes to the front, when a
 * session begins or ends, and every few hours in between
 * ([WidgetRefreshWorker]). Nothing is asked of the server while no widget is
 * on the home screen.
 */
@Singleton
class HomeScreenWidgets @Inject constructor(
    @ApplicationContext private val context: Context,
    private val offline: OfflineRepository,
    private val tokens: TokenStore,
    profileEvents: ProfileEvents,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    internal val upNext: WidgetContents<UpNextWidgetState, UpNextArtwork> = WidgetContents(
        signedOut = UpNextWidgetState.SignedOut,
        bare = UpNextArtwork.NONE,
        read = { readUpNext(offline, tokens, UpNextWidget.MAXIMUM_ROWS) },
        held = { state, inHand -> upNextArtwork(state, inHand, fetch = false) },
        fetch = { state, inHand -> upNextArtwork(state, inHand, fetch = true) },
    )

    internal val comingUp: WidgetContents<ComingUpWidgetState, Map<String, Bitmap>> = WidgetContents(
        signedOut = ComingUpWidgetState.SignedOut,
        bare = emptyMap(),
        read = { readComingUp(offline, tokens) },
        held = { state, inHand -> inHand.filterKeys { it in posterUrls(state) } },
        fetch = { state, inHand -> posters(posterUrls(state), inHand, fetch = true) },
    )

    internal val ticks: WidgetTicks<UpNextArtwork> = WidgetTicks(
        contents = upNext,
        mark = { tapped, onSent ->
            offline.markEpisodeWatched(
                episodeId = tapped.episodeId,
                titleId = tapped.titleId,
                source = UsageEvent.EpisodeSource.WIDGET,
                onSent = onSent,
            ).also {
                // Nobody will open the app for it: it goes with the network.
                if (it is Written.Queued) WidgetRefreshWorker.whenConnected(context)
            }
        },
        unmark = offline::undoMark,
        redraw = { UpNextWidget().updateAll(context) },
        scope = scope,
    )

    /** Conflated: what matters is that something changed, not how often. */
    private val changes = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (change in changes) {
                // One tap can report itself more than once: the write, the
                // queue it emptied and the screen that saw it.
                delay(SETTLE_MS)
                changes.tryReceive()
                quietly {
                    // Otherwise it would wait for the next round, hours from now.
                    if (!refresh()) WidgetRefreshWorker.whenConnected(context)
                }
            }
        }
        // A Plex or Trakt sync that finished, or titles added by the setup.
        scope.launch { merge(profileEvents.watches.drop(1), profileEvents.changes.drop(1)).collect { refreshSoon() } }
    }

    /** Something the widgets show has changed. Returns at once. */
    fun refreshSoon() {
        changes.trySend(Unit)
    }

    /**
     * Reads again for the widgets that are on the home screen, and redraws
     * them.
     *
     * @return false when the server could not be reached for one of them
     */
    internal suspend fun refresh(): Boolean {
        val showsUpNext = context.hasWidget<UpNextWidgetReceiver>()
        val showsComingUp = context.hasWidget<ComingUpWidgetReceiver>()
        coroutineScope {
            if (showsUpNext) launch { upNext.refresh() }
            if (showsComingUp) launch { comingUp.refresh() }
        }
        updateAllWidgets(context)
        // Signed out, there is nothing to reach the server for.
        if (tokens.tokens() == null) return true
        return (!showsUpNext || upNext.isYounger(JUST_READ)) && (!showsComingUp || comingUp.isYounger(JUST_READ))
    }

    /**
     * The app has come to the front, which is soon after or shortly before
     * its user looks at the home screen.
     */
    fun appOpened() {
        scope.launch {
            quietly {
                val stale = (context.hasWidget<UpNextWidgetReceiver>() && !upNext.isYounger(OPENED_AGE)) ||
                    (context.hasWidget<ComingUpWidgetReceiver>() && !comingUp.isYounger(OPENED_AGE))
                if (stale) refreshSoon()
            }
        }
    }

    /** Somebody is signed in, as before or just now. */
    fun signedIn() {
        val upNextClosed = upNext.signedIn()
        val comingUpClosed = comingUp.signedIn()
        if (upNextClosed || comingUpClosed) refreshSoon()
    }

    /** The session has ended; the widgets say so at once. */
    fun signedOut() {
        upNext.signedOut()
        comingUp.signedOut()
        ticks.clear()
        scope.launch { quietly { updateAllWidgets(context) } }
    }

    /** For a widget about to be drawn: waits only when there is nothing to draw yet. */
    internal suspend fun awaitUpNext() = await(upNext) { UpNextWidget().updateAll(context) }

    internal suspend fun awaitComingUp() = await(comingUp) { ComingUpWidget().updateAll(context) }

    private suspend fun await(contents: WidgetContents<*, *>, redraw: suspend () -> Unit) {
        if (contents.shown.value == null) {
            contents.refreshIfOlder(DRAWN_AGE)
        } else if (!contents.isYounger(DRAWN_AGE)) {
            scope.launch {
                quietly {
                    contents.refreshIfOlder(DRAWN_AGE)
                    redraw()
                }
            }
        }
    }

    /** A widget is never worth a crash: the launcher may refuse a redraw. */
    private suspend fun quietly(work: suspend () -> Unit) {
        try {
            work()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The next change, or the next round, draws it again.
        }
    }

    private suspend fun upNextArtwork(state: UpNextWidgetState, inHand: UpNextArtwork, fetch: Boolean): UpNextArtwork {
        val coming = (state as? UpNextWidgetState.Ready)?.entries.orEmpty()
        // A row that still speaks of its mark keeps its own picture.
        val entries = coming + ticks.marks.value.map { it.entry }
        // Only the first episode is ever drawn over its still.
        val stills = listOfNotNull(coming.firstOrNull()?.stillUrl) + ticks.marks.value.mapNotNull { it.entry.stillUrl }
        return UpNextArtwork(
            posters = posters(entries.mapNotNull { it.posterUrl }.toSet(), inHand.posters, fetch),
            stills = stills.distinct().mapNotNull { url ->
                val still = inHand.stills[url]
                    ?: if (fetch && url == coming.firstOrNull()?.stillUrl) WidgetArtwork.load(context, url, still = true) else null
                still?.let { url to it }
            }.toMap(),
        )
    }

    private suspend fun posters(urls: Set<String>, inHand: Map<String, Bitmap>, fetch: Boolean): Map<String, Bitmap> {
        val held = inHand.filterKeys { it in urls }
        return if (fetch) held + WidgetArtwork.posters(context, (urls - held.keys).toList()) else held
    }

    private fun posterUrls(state: ComingUpWidgetState): Set<String> =
        (state as? ComingUpWidgetState.Ready)?.releases.orEmpty()
            .take(ComingUpWidget.MaximumRows)
            .mapNotNull { it.first.posterUrl }
            .toSet()

    private companion object {
        const val SETTLE_MS = 300L

        /** A widget drawn again and again, as on a resize, reads once a minute at most. */
        val DRAWN_AGE: Duration = Duration.ofMinutes(1)
        val OPENED_AGE: Duration = Duration.ofMinutes(5)
        val JUST_READ: Duration = Duration.ofMinutes(1)
    }
}

/** Whether the user has put this widget on a home screen. */
internal inline fun <reified R : GlanceAppWidgetReceiver> Context.hasWidget(): Boolean =
    AppWidgetManager.getInstance(this)
        ?.getAppWidgetIds(ComponentName(this, R::class.java))
        ?.isNotEmpty() == true
