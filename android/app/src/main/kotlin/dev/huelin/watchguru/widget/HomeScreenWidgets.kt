package dev.huelin.watchguru.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.accessibility.AccessibilityManager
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
        kept = { lastUpNext(offline, tokens) },
        read = { readUpNext(offline, tokens) },
        held = ::heldArtwork,
        fetch = ::upNextArtwork,
    )

    internal val comingUp: WidgetContents<ComingUpWidgetState, Map<String, Bitmap>> = WidgetContents(
        signedOut = ComingUpWidgetState.SignedOut,
        bare = emptyMap(),
        kept = { lastComingUp(offline, tokens) },
        read = { readComingUp(offline, tokens) },
        held = { state, inHand -> inHand.filterKeys { it in posterUrls(state) } },
        fetch = { state, inHand -> posters(posterUrls(state), inHand) },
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
        // A redraw that fails must not take the mark with it.
        redraw = { quietly { UpNextWidget().updateAll(context) } },
        saidForMs = ::saidForMs,
        scope = scope,
    )

    /** Conflated: what matters is that something changed, not how often. */
    private val changes = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (change in changes) {
                // Several changes in the app come one after the other, and
                // nobody looks at the home screen meanwhile. A tap on the
                // widget itself reads at once ([WidgetTicks]) and leaves
                // nothing to do here.
                delay(SETTLE_MS)
                changes.tryReceive()
                quietly {
                    // Otherwise it would wait for the next round, hours from now.
                    if (!catchUp()) WidgetRefreshWorker.whenConnected(context)
                }
            }
        }
        // A Plex or Trakt sync that finished, or titles added by the setup.
        scope.launch { merge(profileEvents.watches.drop(1), profileEvents.changes.drop(1)).collect { refreshSoon() } }
    }

    /** Something the widgets show has changed. Returns at once. */
    fun refreshSoon() {
        upNext.changed()
        comingUp.changed()
        changes.trySend(Unit)
    }

    /**
     * Reads again for the widgets that are on the home screen, and redraws
     * them.
     *
     * @return false when the server could not be reached for one of them
     */
    internal suspend fun refresh(): Boolean {
        // A round, or a return to the app: nobody is between two taps.
        ticks.letGoOfOrder()
        upNext.changed()
        comingUp.changed()
        return catchUp()
    }

    /** As [refresh], unless every change so far has been read already. */
    private suspend fun catchUp(): Boolean {
        val showsUpNext = context.hasWidget<UpNextWidgetReceiver>()
        val showsComingUp = context.hasWidget<ComingUpWidgetReceiver>()
        coroutineScope {
            if (showsUpNext) launch { upNext.catchUp() }
            if (showsComingUp) launch { comingUp.catchUp() }
        }
        updateAllWidgets(context)
        // Signed out, there is nothing to reach the server for.
        if (tokens.tokens() == null) return true
        return (!showsUpNext || upNext.shown.value?.fresh == true) &&
            (!showsComingUp || comingUp.shown.value?.fresh == true)
    }

    /**
     * The app has come to the front, which is soon after or shortly before
     * its user looks at the home screen.
     */
    fun appOpened() {
        scope.launch {
            quietly {
                WidgetRefreshWorker.stopIfUnused(context)
                val stale = (context.hasWidget<UpNextWidgetReceiver>() && !upNext.isYounger(OPENED_AGE)) ||
                    (context.hasWidget<ComingUpWidgetReceiver>() && !comingUp.isYounger(OPENED_AGE))
                // Read again rather than only drawn: the rows that come up need
                // their pictures.
                val moved = ticks.forgetOrder()
                if (stale || moved) refresh()
            }
        }
    }

    /** Somebody is signed in, as before or just now. */
    fun signedIn() {
        val upNextClosed = upNext.signedIn()
        val comingUpClosed = comingUp.signedIn()
        if (upNextClosed || comingUpClosed) scope.launch { quietly { refresh() } }
    }

    /** The session has ended; the widgets say so at once. */
    fun signedOut() {
        upNext.signedOut()
        comingUp.signedOut()
        ticks.clear()
        scope.launch {
            quietly {
                offline.dropWidgetLists()
                updateAllWidgets(context)
            }
        }
    }

    /**
     * For a widget about to be drawn: waits only when there is nothing to
     * draw, not even the last list kept on the phone.
     */
    internal suspend fun awaitUpNext() = await(upNext) { UpNextWidget().updateAll(context) }

    internal suspend fun awaitComingUp() = await(comingUp) { ComingUpWidget().updateAll(context) }

    private suspend fun await(contents: WidgetContents<*, *>, redraw: suspend () -> Unit) {
        contents.showKept()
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

    /** The images in hand that a state, or a row that still speaks of its mark, is drawn with. */
    private fun heldArtwork(state: UpNextWidgetState, inHand: UpNextArtwork): UpNextArtwork {
        val drawn = drawn(state)
        val posters = drawn.mapNotNull { it.posterUrl }.toSet()
        val stills = drawn.mapNotNull { it.stillUrl }.toSet()
        return UpNextArtwork(inHand.posters.filterKeys { it in posters }, inHand.stills.filterKeys { it in stills })
    }

    private suspend fun upNextArtwork(state: UpNextWidgetState, inHand: UpNextArtwork): UpNextArtwork {
        val held = heldArtwork(state, inHand)
        val drawn = drawn(state)
        // Only the first episode is ever drawn over its still.
        val still = drawn.firstOrNull()?.stillUrl
        return UpNextArtwork(
            posters = posters(drawn.mapNotNull { it.posterUrl }.toSet(), held.posters),
            stills = if (still == null || still in held.stills) {
                held.stills
            } else {
                held.stills + listOfNotNull(WidgetArtwork.load(context, still, still = true)?.let { still to it })
            },
        )
    }

    /** What the rows show, now and once each mark has had its say. */
    private fun drawn(state: UpNextWidgetState): List<UpNextWidgetEntry> {
        val entries = (state as? UpNextWidgetState.Ready)?.entries.orEmpty()
        val marks = ticks.marks.value
        return upNextRows(entries, emptyList(), ticks.order.value).take(UpNextWidget.MAXIMUM_ROWS).map { it.entry } +
            marks.map { it.entry }
    }

    private suspend fun posters(urls: Set<String>, inHand: Map<String, Bitmap>): Map<String, Bitmap> {
        val held = inHand.filterKeys { it in urls }
        return held + WidgetArtwork.posters(context, (urls - held.keys).toList())
    }

    /**
     * How long a row says what a tap did: about as long as the app's own
     * snackbar, or longer for somebody who has told the phone that they need
     * more time to read or to act.
     */
    private fun saidForMs(): Long {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        if (manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return SAID_FOR_MS
        return manager.getRecommendedTimeoutMillis(
            SAID_FOR_MS.toInt(),
            AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT,
        ).toLong()
    }

    private fun posterUrls(state: ComingUpWidgetState): Set<String> =
        (state as? ComingUpWidgetState.Ready)?.releases.orEmpty()
            .take(ComingUpWidget.MaximumRows)
            .mapNotNull { it.first.posterUrl }
            .toSet()

    private companion object {
        const val SETTLE_MS = 2_000L
        const val SAID_FOR_MS = 8_000L

        /** A widget drawn again and again, as on a resize, reads once a minute at most. */
        val DRAWN_AGE: Duration = Duration.ofMinutes(1)
        val OPENED_AGE: Duration = Duration.ofMinutes(5)
    }
}

/** Whether the user has put this widget on a home screen. */
internal inline fun <reified R : GlanceAppWidgetReceiver> Context.hasWidget(): Boolean =
    AppWidgetManager.getInstance(this)
        ?.getAppWidgetIds(ComponentName(this, R::class.java))
        ?.isNotEmpty() == true
