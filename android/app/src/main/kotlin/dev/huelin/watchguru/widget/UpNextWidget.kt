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
import androidx.glance.unit.ColorProvider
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
 * progress is a bar. What it shows is held by [HomeScreenWidgets] and
 * collected in the content, so a change reaches a widget that is being drawn
 * as well as one that is not (#417).
 */
class UpNextWidget : GlanceAppWidget() {

    /**
     * The real size, not a bucket: the large size lists as many rows as fit
     * the height the user gave it, since a clipped last row reads as a
     * rendering fault rather than a list that continues.
     */
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dependencies = context.widgetDependencies()
        val widgets = dependencies.widgets()
        widgets.awaitUpNext()

        provideContent {
            // Collected rather than read once: while the widget's session is
            // alive, a redraw recomposes this content without running
            // provideGlance again, and a value read above would be stale.
            val content by widgets.upNext.shown.collectAsState()
            val marks by widgets.ticks.marks.collectAsState()
            val wallpaperColours by dependencies.appearance().wallpaperColours.collectAsState()
            GlanceTheme(colors = widgetColors(wallpaperColours)) {
                content?.let { Content(it.state, marks, it.artwork) }
            }
        }
    }

    @Composable
    private fun Content(state: UpNextWidgetState, marks: List<WidgetMark>, artwork: UpNextArtwork) {
        val context = LocalContext.current
        val wide = LocalSize.current.width >= 200.dp
        val tall = LocalSize.current.height >= 180.dp
        val rows = when (state) {
            is UpNextWidgetState.Ready -> upNextRows(state.entries, marks)
            // The last episode of the last series: its row still offers Undo.
            is UpNextWidgetState.Empty -> upNextRows(emptyList(), marks)
            else -> emptyList()
        }
        val first = rows.firstOrNull()?.entry
        val still = first?.stillUrl?.let { artwork.stills[it] }
        val onStill = !wide && still != null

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
            if (!wide && still != null) StillBackground(still)
            Column(
                modifier = GlanceModifier.fillMaxSize().padding(12.dp),
                verticalAlignment = if (onStill) Alignment.Bottom else Alignment.Top,
            ) {
                when {
                    // Narrow and tall still gets the single episode: the
                    // list needs the width for its buttons.
                    rows.isNotEmpty() && tall && wide -> {
                        WidgetHeading(context.getString(R.string.widget_up_next))
                        val fontScale = context.resources.configuration.fontScale
                        // Two lines of text and the 4 dp bar with its 4 dp gap,
                        // or the button, which is as high as the poster.
                        val row = rowHeight(48.dp, textSp = 14f + 12f, extra = 8.dp, gap = 10.dp, fontScale = fontScale)
                        val fit = rowsThatFit(LocalSize.current.height, heading = headingHeight(fontScale), row = row)
                        rows.take(fit.coerceAtMost(MAXIMUM_ROWS)).forEach { shown ->
                            Spacer(GlanceModifier.height(10.dp))
                            ListRow(shown, shown.entry.posterUrl?.let { artwork.posters[it] })
                        }
                    }
                    rows.isNotEmpty() && wide -> Medium(rows.first(), first?.posterUrl?.let { artwork.posters[it] })
                    rows.isNotEmpty() -> Small(rows.first(), onStill)
                    state is UpNextWidgetState.SignedOut -> WidgetMessage(R.string.widget_signed_out)
                    state is UpNextWidgetState.Unavailable -> WidgetMessage(
                        if (state.offline) R.string.widget_offline else R.string.widget_unavailable
                    )
                    else -> WidgetMessage(R.string.widget_nothing_next)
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

    /**
     * Small: series, episode and progress, over the still when there is one.
     * The button joins them where the height has room for its 48 dp.
     */
    @Composable
    private fun ColumnScope.Small(row: UpNextRow, onStill: Boolean) {
        val context = LocalContext.current
        val roomForButton = LocalSize.current.height >= 150.dp
        if (roomForButton) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = GlanceModifier.defaultWeight()) {
                    WidgetHeading(context.getString(R.string.widget_up_next), onImage = onStill)
                }
                RowAction(row, onImage = onStill)
            }
        } else {
            WidgetHeading(context.getString(R.string.widget_up_next), onImage = onStill)
        }
        // With the button the text goes to the bottom, over the scrim.
        if (!onStill || roomForButton) Spacer(GlanceModifier.defaultWeight())
        Text(
            text = row.entry.title,
            maxLines = 2,
            style = TextStyle(
                color = if (onStill) OnImage else GlanceTheme.colors.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
        EpisodeText(row, if (onStill) OnImageSecondary else GlanceTheme.colors.onSurfaceVariant)
        Spacer(GlanceModifier.height(6.dp))
        WidgetProgress(row.entry.progress, onImage = onStill)
    }

    /** Medium: the poster, the episode and progress, and the button beside them. */
    @Composable
    private fun Medium(row: UpNextRow, poster: Bitmap?) {
        val context = LocalContext.current
        val entry = row.entry
        Row(modifier = GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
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
                EpisodeText(row, GlanceTheme.colors.onSurfaceVariant)
                Spacer(GlanceModifier.height(6.dp))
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
            Spacer(GlanceModifier.width(4.dp))
            RowAction(row)
        }
    }

    /** Large: one series per row, each with its own button. */
    @Composable
    private fun ListRow(row: UpNextRow, poster: Bitmap?) {
        val context = LocalContext.current
        val entry = row.entry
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
                    EpisodeText(row, GlanceTheme.colors.onSurfaceVariant)
                    Spacer(GlanceModifier.height(4.dp))
                    WidgetProgress(entry.progress)
                }
            }
            Spacer(GlanceModifier.width(4.dp))
            RowAction(row)
        }
    }

    /** The episode, or for a few seconds what the tap on it did. */
    @Composable
    private fun EpisodeText(row: UpNextRow, colour: ColorProvider) {
        val context = LocalContext.current
        Text(
            text = rowLine(context, row),
            // Read short, heard in full (#381).
            modifier = GlanceModifier.semantics { contentDescription = rowLine(context, row, spoken = true) },
            maxLines = 1,
            style = TextStyle(color = colour, fontSize = 12.sp),
        )
    }

    /**
     * What a row's button does now: mark the episode, or take the mark back.
     *
     * Every state keeps the 48 dp, the least a finger needs, so that the text
     * beside it stays put. The round button inside is smaller.
     */
    @Composable
    private fun RowAction(row: UpNextRow, onImage: Boolean = false) {
        val context = LocalContext.current
        val eventId = row.mark?.eventId
        when {
            eventId != null -> Box(
                modifier = GlanceModifier
                    .height(48.dp)
                    .clickable(actionRunCallback<UndoMarkAction>(UndoMarkAction.parameters(row.entry, eventId)))
                    .padding(horizontal = 8.dp)
                    .semantics {
                        contentDescription = context.getString(
                            R.string.widget_cd_undo,
                            EpisodePlace.spoken(row.entry.episodeCode, context.resources),
                            row.entry.title,
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = context.getString(R.string.action_undo),
                    maxLines = 1,
                    style = TextStyle(
                        color = if (onImage) OnImage else GlanceTheme.colors.primary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }

            row.mark == null || row.mark.mayBeMarked -> Box(
                modifier = GlanceModifier
                    .size(48.dp)
                    .clickable(actionRunCallback<MarkWatchedAction>(MarkWatchedAction.parameters(row.entry))),
                contentAlignment = Alignment.Center,
            ) {
                CheckCircle(
                    fill = GlanceTheme.colors.primary,
                    check = GlanceTheme.colors.onPrimary,
                    description = context.getString(
                        R.string.widget_cd_mark_watched,
                        EpisodePlace.spoken(row.entry.episodeCode, context.resources),
                        row.entry.title,
                    ),
                )
            }

            // On its way back: not watched, and not to be marked just yet.
            row.mark.phase == WidgetMark.Phase.UNDOING -> Spacer(GlanceModifier.size(48.dp))

            // Watched, and nothing to press: the line beside it says so.
            else -> Box(modifier = GlanceModifier.size(48.dp), contentAlignment = Alignment.Center) {
                CheckCircle(
                    fill = GlanceTheme.colors.secondaryContainer,
                    check = GlanceTheme.colors.onSecondaryContainer,
                    description = null,
                )
            }
        }
    }

    @Composable
    private fun CheckCircle(fill: ColorProvider, check: ColorProvider, description: String?) {
        Box(
            modifier = GlanceModifier.size(36.dp).background(fill).cornerRadius(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_check),
                contentDescription = description,
                colorFilter = ColorFilter.tint(check),
                modifier = GlanceModifier.size(18.dp),
            )
        }
    }

    internal companion object {
        /** What the large size shows, and so what is worth loading at all. */
        const val MAXIMUM_ROWS = 4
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

/** The second line of a row: the episode, or what became of the tap on it. */
private fun rowLine(context: Context, row: UpNextRow, spoken: Boolean = false): String {
    val place = if (spoken) {
        EpisodePlace.spoken(row.entry.episodeCode, context.resources)
    } else {
        EpisodePlace.short(row.entry.episodeCode, context.resources)
    }
    return when (row.mark?.phase) {
        WidgetMark.Phase.SENDING, WidgetMark.Phase.MARKED -> context.getString(R.string.widget_marked, place)
        WidgetMark.Phase.REFUSED -> context.getString(R.string.widget_refused, place)
        WidgetMark.Phase.UNDOING, null -> episodeLine(context, row.entry, spoken)
    }
}
