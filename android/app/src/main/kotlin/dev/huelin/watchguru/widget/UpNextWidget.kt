package dev.huelin.watchguru.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dev.huelin.watchguru.MainActivity
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.EpisodePlace

/**
 * What to watch next, on the home screen.
 *
 * The widget is a view onto the same [OfflineRepository][
 * dev.huelin.watchguru.data.OfflineRepository] the screens use, so it shows
 * what the app shows and a mark made here takes the same route to the server --
 * including the queue, when there is no signal. Nothing about the network,
 * caching or replay is reimplemented here; a widget with its own client is a
 * second app that disagrees with the first one.
 *
 * Poster-first like the app (#281): the small size is the episode's still
 * with the text over it, the wider sizes put the poster beside each row, and
 * progress is a bar. Images come through [WidgetArtwork], decoded before the
 * content is composed.
 */
class UpNextWidget : GlanceAppWidget() {

    /**
     * Three sizes rather than one that stretches.
     *
     * `Responsive` asks for the content once per size and lets the launcher
     * pick, which is what makes resizing instant instead of a round trip
     * through `provideGlance`.
     */
    /**
     * The real size, not a bucket: the large size lists as many rows as fit
     * the height the user gave it, since a clipped last row reads as a
     * rendering fault rather than a list that continues.
     */
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // Loaded before provideContent, not inside it: the content lambda is
        // recomposed and must stay free of suspending work.
        val state = loadUpNextWidgetState(context, limit = MaximumRows)
        val artwork = (state as? UpNextWidgetState.Ready)?.let { ready ->
            val first = ready.entries.first()
            Artwork(
                posters = WidgetArtwork.posters(context, ready.entries.map { it.posterUrl }),
                still = WidgetArtwork.load(context, first.stillUrl, still = true),
            )
        } ?: Artwork(emptyMap(), null)
        val appearance = context.widgetDependencies().appearance()

        provideContent {
            // Collected rather than read once: while the widget's session is
            // alive, a redraw recomposes this content without running
            // provideGlance again, and a value read above would be stale.
            val wallpaperColours by appearance.wallpaperColours.collectAsState()
            GlanceTheme(colors = widgetColors(wallpaperColours)) {
                Content(state, artwork)
            }
        }
    }

    /** Decoded images, by poster URL, and the first episode's still. */
    private class Artwork(val posters: Map<String, Bitmap>, val still: Bitmap?) {
        fun poster(entry: UpNextWidgetEntry): Bitmap? = entry.posterUrl?.let { posters[it] }
    }

    @Composable
    private fun Content(state: UpNextWidgetState, artwork: Artwork) {
        val context = LocalContext.current
        val wide = LocalSize.current.width >= 200.dp
        val tall = LocalSize.current.height >= 180.dp
        val first = (state as? UpNextWidgetState.Ready)?.entries?.first()
        val onStill = first != null && !wide && artwork.still != null

        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .widgetSurface(GlanceTheme.colors.widgetBackground)
                // A tap opens the series shown (#226), or the app when there
                // is none, so the empty and error states are a way in rather
                // than a dead end.
                .clickable(
                    if (first != null) {
                        actionStartActivity(context.appLink("titles/${first.titleId}"))
                    } else {
                        actionStartActivity<MainActivity>()
                    }
                ),
        ) {
            if (onStill) StillBackground(artwork.still!!)
            Column(
                modifier = GlanceModifier.fillMaxSize().padding(12.dp),
                verticalAlignment = if (onStill) Alignment.Bottom else Alignment.Top,
            ) {
                when (state) {
                    is UpNextWidgetState.SignedOut -> WidgetMessage(R.string.widget_signed_out)
                    is UpNextWidgetState.Empty -> WidgetMessage(R.string.widget_nothing_next)
                    is UpNextWidgetState.Unavailable -> WidgetMessage(
                        if (state.offline) R.string.widget_offline else R.string.widget_unavailable
                    )

                    is UpNextWidgetState.Ready -> when {
                        // Narrow and tall still gets the single episode: the
                        // list needs the width for its buttons.
                        tall && wide -> {
                            WidgetHeading(context.getString(R.string.widget_up_next))
                            val fontScale = context.resources.configuration.fontScale
                            // Two lines of text and the 4 dp bar with its 4 dp gap.
                            val row = rowHeight(48.dp, textSp = 14f + 12f, extra = 8.dp, gap = 10.dp, fontScale = fontScale)
                            val fit = rowsThatFit(LocalSize.current.height, heading = headingHeight(fontScale), row = row)
                            state.entries.take(fit.coerceAtMost(MaximumRows)).forEach { entry ->
                                Spacer(GlanceModifier.height(10.dp))
                                ListRow(entry, artwork.poster(entry))
                            }
                        }
                        wide -> Medium(state.entries.first(), artwork.poster(state.entries.first()))
                        else -> Small(state.entries.first(), onStill)
                    }
                }
            }
        }
    }

    /** The still, edge to edge, darkened at the bottom for the text. */
    @Composable
    private fun StillBackground(still: Bitmap) {
        Image(
            provider = ImageProvider(still),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = GlanceModifier.fillMaxSize(),
        )
        Image(
            provider = ImageProvider(R.drawable.widget_scrim),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier.fillMaxSize(),
        )
    }

    /** Small: series, episode and progress, over the still when there is one. */
    @Composable
    private fun ColumnScope.Small(entry: UpNextWidgetEntry, onStill: Boolean) {
        val context = LocalContext.current
        WidgetHeading(context.getString(R.string.widget_up_next), onImage = onStill)
        if (!onStill) Spacer(GlanceModifier.defaultWeight())
        Text(
            text = entry.title,
            maxLines = 2,
            style = TextStyle(
                color = if (onStill) OnImage else GlanceTheme.colors.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
        Text(
            text = episodeLine(context, entry),
            // Read short, heard in full (#381).
            modifier = GlanceModifier.semantics { contentDescription = episodeLine(context, entry, spoken = true) },
            maxLines = 1,
            style = TextStyle(
                color = if (onStill) OnImageSecondary else GlanceTheme.colors.onSurfaceVariant,
                fontSize = 12.sp,
            ),
        )
        Spacer(GlanceModifier.height(6.dp))
        WidgetProgress(entry.progress, onImage = onStill)
    }

    /** Medium: the poster, the episode, progress and the Watched button. */
    @Composable
    private fun Medium(entry: UpNextWidgetEntry, poster: Bitmap?) {
        val context = LocalContext.current
        Row(modifier = GlanceModifier.fillMaxSize()) {
            WidgetPoster(poster, width = 52.dp)
            Spacer(GlanceModifier.width(12.dp))
            Column(modifier = GlanceModifier.defaultWeight()) {
                WidgetHeading(context.getString(R.string.widget_up_next))
                Text(
                    text = entry.title,
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Text(
                    text = episodeLine(context, entry),
                    // Read short, heard in full (#381).
                    modifier = GlanceModifier.semantics { contentDescription = episodeLine(context, entry, spoken = true) },
                    maxLines = 1,
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                )
                Spacer(GlanceModifier.defaultWeight())
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        WidgetProgress(entry.progress)
                        Spacer(GlanceModifier.height(2.dp))
                        Text(
                            // getQuantityString rather than getString: Glance has
                            // no pluralStringResource, and this is the same label
                            // the app's own progress bars carry.
                            text = context.resources.getQuantityString(
                                R.plurals.cd_progress,
                                entry.airedEpisodes,
                                entry.watchedEpisodes,
                                entry.airedEpisodes,
                            ),
                            maxLines = 1,
                            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
                        )
                    }
                    Spacer(GlanceModifier.width(8.dp))
                    MarkWatchedButton(entry, compact = false)
                }
            }
        }
    }

    /** Large: one series per row, each with its own button. */
    @Composable
    private fun ListRow(entry: UpNextWidgetEntry, poster: Bitmap?) {
        val context = LocalContext.current
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier
                    .defaultWeight()
                    .clickable(actionStartActivity(context.appLink("titles/${entry.titleId}"))),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WidgetPoster(poster, width = 32.dp)
                Spacer(GlanceModifier.width(10.dp))
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = entry.title,
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceTheme.colors.onBackground,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    Text(
                        text = episodeLine(context, entry),
                        // Read short, heard in full (#381).
                        modifier = GlanceModifier.semantics { contentDescription = episodeLine(context, entry, spoken = true) },
                        maxLines = 1,
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                    )
                    Spacer(GlanceModifier.height(4.dp))
                    WidgetProgress(entry.progress)
                }
            }
            Spacer(GlanceModifier.width(8.dp))
            MarkWatchedButton(entry, compact = true)
        }
    }

    /**
     * The mark button: a pill with "Watched", or a round check on the large
     * size where four rows share the width.
     *
     * A `Box` rather than Glance's `Button`, so the tap target is the whole
     * shape and its colours come from the theme above rather than from a
     * component with its own idea of them.
     */
    @Composable
    private fun MarkWatchedButton(entry: UpNextWidgetEntry, compact: Boolean) {
        val context = LocalContext.current
        val action = actionRunCallback<MarkWatchedAction>(MarkWatchedAction.parameters(entry))
        if (compact) {
            Box(
                modifier = GlanceModifier
                    .size(36.dp)
                    .background(GlanceTheme.colors.primary)
                    .cornerRadius(18.dp)
                    .clickable(action),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_check),
                    contentDescription = context.getString(
                        R.string.widget_cd_mark_watched, EpisodePlace.spoken(entry.episodeCode, context.resources), entry.title,
                    ),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary),
                    modifier = GlanceModifier.size(18.dp),
                )
            }
        } else {
            Box(
                modifier = GlanceModifier
                    .background(GlanceTheme.colors.primary)
                    .cornerRadius(16.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .clickable(action),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = context.getString(R.string.widget_mark_watched),
                    style = TextStyle(
                        color = GlanceTheme.colors.onPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }
        }
    }

    private companion object {
        /** What the large size shows, and so what is worth loading at all. */
        const val MaximumRows = 4
    }
}

/** `S2 E5 · Episode name`, or just the place when the name is unknown. */
internal fun episodeLine(context: Context, entry: UpNextWidgetEntry, spoken: Boolean = false): String {
    val place = if (spoken) {
        EpisodePlace.spoken(entry.episodeCode, context.resources)
    } else {
        EpisodePlace.short(entry.episodeCode, context.resources)
    }
    return entry.episodeName
        ?.let { context.getString(R.string.widget_episode_named, place, it) }
        ?: place
}
