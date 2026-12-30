package dev.huelin.watchguru.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dev.huelin.watchguru.MainActivity
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.ComingUpResponse
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.OfflineRepository
import dev.huelin.watchguru.data.TokenStore
import dev.huelin.watchguru.ui.home.ComingUpGroup
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle as DayTextStyle
import java.util.Locale

/**
 * New episodes of the series in the library, by day (#281).
 *
 * Read through the same [OfflineRepository][dev.huelin.watchguru.data.OfflineRepository]
 * as the app, so it keeps the last answer for a phone without signal. Redrawn
 * shortly after every midnight (see [ComingUpWidgetReceiver]), so yesterday's
 * episode leaves and "Tomorrow" turns into "Today" without the app.
 */
class ComingUpWidget : GlanceAppWidget() {

    /** The real size, so the list holds as many rows as fit and none clipped. */
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dependencies = context.widgetDependencies()
        val widgets = dependencies.widgets()
        widgets.awaitComingUp()
        scheduleMidnightRedraw(context)

        provideContent {
            // Collected, not read once: see [WidgetContents].
            val content by widgets.comingUp.shown.collectAsState()
            val wallpaperColours by dependencies.appearance().wallpaperColours.collectAsState()
            GlanceTheme(colors = widgetColors(wallpaperColours)) {
                content?.let { Content(it.state, it.artwork) }
            }
        }
    }

    @Composable
    private fun Content(state: ComingUpWidgetState, posters: Map<String, Bitmap>) {
        val context = LocalContext.current
        val wide = LocalSize.current.width >= 200.dp
        val tall = LocalSize.current.height >= 180.dp

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .widgetSurface(GlanceTheme.colors.widgetBackground)
                .padding(12.dp)
                .clickable(
                    when {
                        state is ComingUpWidgetState.SignedOut -> actionStartActivity<MainActivity>()
                        // Small shows one release: a tap opens that series, as on iOS.
                        state is ComingUpWidgetState.Ready && !wide ->
                            actionStartActivity(context.appLink("titles/${state.releases.first().first.titleId}"))
                        else -> actionStartActivity(context.appLink(COMING_UP_PATH))
                    }
                ),
        ) {
            when (state) {
                is ComingUpWidgetState.SignedOut -> WidgetMessage(R.string.widget_signed_out)
                is ComingUpWidgetState.Empty -> WidgetMessage(R.string.widget_nothing_coming_up)
                is ComingUpWidgetState.Unavailable -> WidgetMessage(
                    if (state.offline) R.string.widget_offline else R.string.widget_unavailable
                )

                is ComingUpWidgetState.Ready -> if (wide) {
                    WidgetHeading(context.getString(R.string.widget_coming_up))
                    val fontScale = context.resources.configuration.fontScale
                    val row = if (tall) {
                        rowHeight(48.dp, textSp = 14f + 12f + 11f, extra = 0.dp, gap = 10.dp, fontScale = fontScale)
                    } else {
                        rowHeight(36.dp, textSp = 14f + 12f, extra = 0.dp, gap = 6.dp, fontScale = fontScale)
                    }
                    val fit = rowsThatFit(LocalSize.current.height, heading = headingHeight(fontScale), row = row)
                    val shown = state.releases.take(fit.coerceAtMost(MaximumRows))
                    shown.forEachIndexed { index, release ->
                        Spacer(GlanceModifier.height(if (tall) 10.dp else 6.dp))
                        val newDay = index == 0 || shown[index - 1].first.airDate != release.first.airDate
                        ReleaseRow(
                            release = release,
                            day = if (newDay) dayLabel(context, release.first.airDate, state.today) else "",
                            poster = release.first.posterUrl?.let { posters[it] },
                            tall = tall,
                        )
                    }
                } else {
                    NextRelease(state.releases.first(), state.today, posters)
                }
            }
        }
    }

    /** Small: the next release, its day large. */
    @Composable
    private fun NextRelease(release: ComingUpGroup, today: LocalDate, posters: Map<String, Bitmap>) {
        val context = LocalContext.current
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                WidgetHeading(context.getString(R.string.widget_coming_up))
                Text(
                    text = dayLabel(context, release.first.airDate, today),
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.primary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            WidgetPoster(release.first.posterUrl?.let { posters[it] }, width = 26.dp)
        }
        Spacer(GlanceModifier.height(4.dp))
        Text(
            text = release.first.primaryTitle,
            maxLines = 2,
            style = TextStyle(
                color = GlanceTheme.colors.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
        Text(
            text = releaseLine(context, release),
            maxLines = 1,
            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
        )
        releaseDetail(context, release)?.let {
            Text(
                text = it,
                maxLines = 1,
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
            )
        }
    }

    /** Medium and large: the day once beside its first release, the poster, the series. */
    @Composable
    private fun ReleaseRow(release: ComingUpGroup, day: String, poster: Bitmap?, tall: Boolean) {
        val context = LocalContext.current
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .clickable(actionStartActivity(context.appLink("titles/${release.first.titleId}"))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Two lines allowed: "Aujourd'hui" or "Miércoles" at a large font
            // wraps rather than being cut.
            Text(
                text = day,
                maxLines = 2,
                style = TextStyle(
                    color = GlanceTheme.colors.primary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = GlanceModifier.width(76.dp),
            )
            WidgetPoster(poster, width = if (tall) 32.dp else 24.dp)
            Spacer(GlanceModifier.width(10.dp))
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = release.first.primaryTitle,
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onBackground,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Text(
                    text = releaseLine(context, release),
                    maxLines = 1,
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                )
                if (tall) {
                    releaseDetail(context, release)?.let {
                        Text(
                            text = it,
                            maxLines = 1,
                            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
                        )
                    }
                }
            }
        }
    }

    internal companion object {
        /** What the large size shows, and so the posters worth loading. */
        const val MaximumRows = 6

        /** How far ahead it asks; the large size shows a week, two keep it useful offline. */
        const val DAYS = 14L

        const val COMING_UP_PATH = "coming-up"
    }
}

/**
 * How many list rows fit below the heading in a widget of [height], with the
 * 12 dp padding top and bottom; at least one.
 */
internal fun rowsThatFit(height: Dp, heading: Dp, row: Dp): Int =
    ((height - 24.dp - heading) / row).toInt().coerceAtLeast(1)

/**
 * A list row's height: the poster or the text beside it, whichever is
 * taller at the user's font size, and the gap below.
 *
 * @param textSp the font sizes of the row's lines added up; a line takes
 *   about 1.35 times its size with Android's font padding
 */
internal fun rowHeight(poster: Dp, textSp: Float, extra: Dp, gap: Dp, fontScale: Float): Dp =
    maxOf(poster, (textSp * LINE_HEIGHT * fontScale).dp + extra) + gap

/** The heading's height at the user's font size. */
internal fun headingHeight(fontScale: Float): Dp = (12f * LINE_HEIGHT * fontScale).dp + 4.dp

private const val LINE_HEIGHT = 1.35f

/** What the Coming up widget draws. */
sealed interface ComingUpWidgetState {
    data object SignedOut : ComingUpWidgetState
    data object Empty : ComingUpWidgetState
    data class Unavailable(val offline: Boolean) : ComingUpWidgetState
    /**
     * One row per series per day, in day order, today's first.
     *
     * @param today the day the rows were picked for, and "Today" is said of
     */
    data class Ready(val releases: List<ComingUpGroup>, val today: LocalDate) : ComingUpWidgetState
}

/** Reads the week ahead; without an answer, what is left of the last one. */
internal suspend fun readComingUp(offline: OfflineRepository, tokens: TokenStore): WidgetReading<ComingUpWidgetState> {
    if (tokens.tokens() == null) return WidgetReading(ComingUpWidgetState.SignedOut, fresh = true)
    val today = LocalDate.now()
    val result = offline.comingUpNow(today, today.plusDays(ComingUpWidget.DAYS - 1))
    if (result is ApiResult.Success) return WidgetReading(result.value.toState(today), fresh = true)
    if (tokens.tokens() == null) return WidgetReading(ComingUpWidgetState.SignedOut, fresh = true)
    return WidgetReading(
        lastComingUp(offline, tokens)
            ?: ComingUpWidgetState.Unavailable(offline = result is ApiResult.Failure.Offline),
        fresh = false,
    )
}

/** The last week ahead there is on the phone, or null. */
internal fun lastComingUp(offline: OfflineRepository, tokens: TokenStore): ComingUpWidgetState? =
    if (tokens.tokens() == null) ComingUpWidgetState.SignedOut else offline.keptComingUp()?.toState(LocalDate.now())

private fun List<ComingUpResponse>.toState(today: LocalDate): ComingUpWidgetState =
    comingUpRows(this, today)
        .let { if (it.isEmpty()) ComingUpWidgetState.Empty else ComingUpWidgetState.Ready(it, today) }

/**
 * The calendar's rows from today on: a series' episodes on one day are one row,
 * as on the app's calendar, and what is already watched is left out. A cached
 * answer can hold days that have passed; they go here.
 */
internal fun comingUpRows(episodes: List<ComingUpResponse>, today: LocalDate): List<ComingUpGroup> =
    episodes
        .filter { !it.airDate.isBefore(today) }
        .groupBy { it.airDate }
        .toSortedMap()
        .flatMap { (_, day) -> day.groupBy { it.titleId }.values.map { ComingUpGroup(it) } }
        .filterNot { it.watched }

/** "Today", "Tomorrow", a weekday within the week, a date beyond it. */
internal fun dayLabel(context: Context, day: LocalDate, today: LocalDate): String {
    val days = today.until(day, java.time.temporal.ChronoUnit.DAYS)
    val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
    return when {
        days <= 0 -> context.getString(R.string.coming_up_today)
        days == 1L -> context.getString(R.string.coming_up_tomorrow)
        days < 7 -> day.dayOfWeek.getDisplayName(DayTextStyle.FULL, locale)
            .replaceFirstChar { it.titlecase(locale) }
        else -> DateUtils.formatDateTime(
            context,
            day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
        )
    }
}

/** `S2 E5 · Name`, or `S2 E1–E8 · 8 episodes`, as the calendar shows it. */
internal fun releaseLine(context: Context, release: ComingUpGroup): String {
    val place = release.firstPlace(context.resources)
    return release.placeRange(context.resources)?.let { range ->
        "$range · " + context.resources.getQuantityString(
            R.plurals.coming_up_episode_count, release.episodes.size, release.episodes.size,
        )
    } ?: (release.first.episodeName?.let { "$place · $it" } ?: place)
}

/** "Season finale · Netflix", whichever of the two are known. */
internal fun releaseDetail(context: Context, release: ComingUpGroup): String? {
    val badge = when (release.kind) {
        ComingUpResponse.Kind.EPISODE, ComingUpResponse.Kind.unknown_default_open_api -> null
        ComingUpResponse.Kind.SERIES_PREMIERE -> context.getString(R.string.badge_series_premiere)
        ComingUpResponse.Kind.SEASON_PREMIERE -> context.getString(R.string.badge_new_season)
        ComingUpResponse.Kind.MID_SEASON_FINALE -> context.getString(R.string.badge_mid_season_finale)
        ComingUpResponse.Kind.SEASON_FINALE -> context.getString(R.string.badge_season_finale)
    }
    return listOfNotNull(badge, release.first.serviceName).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/**
 * Asks for a redraw just after the coming midnight.
 *
 * Inexact and not waking the phone ([AlarmManager.RTC]): it fires with the
 * first thing that wakes the phone after midnight, which is soon enough for a
 * day label and costs no battery of its own. One alarm, replaced each time.
 */
private fun scheduleMidnightRedraw(context: Context) {
    val manager = context.getSystemService(AlarmManager::class.java) ?: return
    val ids = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, ComingUpWidgetReceiver::class.java))
    val intent = Intent(context, ComingUpWidgetReceiver::class.java)
        .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
    val pending = PendingIntent.getBroadcast(
        context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    if (ids.isEmpty()) {
        manager.cancel(pending)
        return
    }
    val midnight = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault())
        .toInstant().toEpochMilli() + MIDNIGHT_SLACK_MS
    manager.set(AlarmManager.RTC, midnight, pending)
}

/** A minute past, so a clock a little behind still lands on the new day. */
private const val MIDNIGHT_SLACK_MS = 60_000L

/** The manifest's way in to [ComingUpWidget]. */
class ComingUpWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget get() = ComingUpWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetRefreshWorker.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetRefreshWorker.stopIfUnused(context)
    }
}
