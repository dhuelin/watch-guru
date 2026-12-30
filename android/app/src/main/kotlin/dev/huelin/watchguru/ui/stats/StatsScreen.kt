package dev.huelin.watchguru.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.text.NumberFormat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.Bucket
import dev.huelin.watchguru.api.models.DayBucket
import dev.huelin.watchguru.api.models.WatchStats
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.FullScreenMessage
import dev.huelin.watchguru.ui.components.PullScrollable
import dev.huelin.watchguru.ui.components.StatsSkeleton
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.imports.BringHistoryDialog
import dev.huelin.watchguru.ui.share.ShareCard
import dev.huelin.watchguru.ui.share.rememberShareCardSharer
import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * What a person has watched, as figures rather than a list.
 *
 * Everything here is computed server-side over the append-only event log, so
 * the screen is a rendering of a single answer rather than an arithmetic of
 * its own -- which is what keeps the hero figure and the breakdowns from
 * disagreeing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLibrary: () -> Unit,
    viewModel: StatsViewModel = hiltViewModel(),
) {
    val state by viewModel.stats.collectAsStateWithLifecycle()
    val period by viewModel.period.collectAsStateWithLifecycle()
    var bringingHistory by rememberSaveable { mutableStateOf(false) }
    if (bringingHistory) {
        BringHistoryDialog(
            onDismiss = { bringingHistory = false },
            onSeeLibrary = onOpenLibrary,
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_stats)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        when (val current = state) {
            is UiState.Loading -> StatsSkeleton(Modifier.padding(padding))

            is UiState.Error -> ErrorView(
                failure = current.failure,
                onRetry = viewModel::load,
                modifier = Modifier.padding(padding),
            )

            else -> {
                val stats = current.contentOrNull()
                if (stats == null) {
                    Box(Modifier.padding(padding)) {
                        PullScrollable {
                            FullScreenMessage(
                                icon = Icons.Outlined.BarChart,
                                message = stringResource(R.string.empty_stats),
                                actionLabel = stringResource(R.string.action_find_something),
                                onAction = onOpenSearch,
                                secondActionLabel = stringResource(R.string.bring_history_title),
                                onSecondAction = { bringingHistory = true },
                            )
                        }
                    }
                } else {
                    StatsContent(
                        stats = stats,
                        period = period,
                        onPeriod = viewModel::setPeriod,
                        onOpenSearch = onOpenSearch,
                        modifier = Modifier.padding(padding),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsContent(
    stats: WatchStats,
    period: StatsPeriod,
    onPeriod: (StatsPeriod) -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        PeriodSelector(period = period, onPeriod = onPeriod)

        // Nothing watched in this period is a real answer, not an error, and
        // it must not look like a broken screen full of zeroes.
        if (stats.totalMinutes == 0L) {
            Text(
                text = stringResource(R.string.empty_stats_period),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 24.dp),
            )
            OutlinedButton(onClick = onOpenSearch, modifier = Modifier.padding(top = 12.dp)) {
                Text(stringResource(R.string.action_find_something))
            }
            Streaks(stats, modifier = Modifier.padding(top = 24.dp))
            stats.byDay?.let { ActivityGrid(it, modifier = Modifier.padding(top = 32.dp)) }
            return@Column
        }

        HeroCard(stats, period, modifier = Modifier.padding(top = 24.dp))
        Streaks(stats, modifier = Modifier.padding(top = 24.dp))
        // Null from a server that predates the grid.
        stats.byDay?.let { ActivityGrid(it, modifier = Modifier.padding(top = 32.dp)) }

        // One month of data is not a shape, and drawing a single bar would be
        // a chart pretending to be one.
        if (stats.byMonth.size > 1) {
            SectionHeading(stringResource(R.string.stats_by_month), Modifier.padding(top = 32.dp))
            MonthlyChart(stats.byMonth, modifier = Modifier.padding(top = 8.dp))
        }

        Breakdown(stringResource(R.string.stats_top_titles), stats.topTitles)
        Breakdown(stringResource(R.string.stats_by_genre), stats.byGenre)
        // Only for those who watch any (#263); null from an older server.
        stats.anime?.takeIf { it.viewings > 0 }?.let { AnimeTiles(it, stats.totalMinutes) }
        Breakdown(stringResource(R.string.stats_by_service), stats.byService)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeriodSelector(period: StatsPeriod, onPeriod: (StatsPeriod) -> Unit) {
    // One filter row above everything it scopes, rather than a control per
    // section: every figure below moves together, and the row says so.
    //
    // Segmented rather than filter chips: exactly one period is always
    // selected, which is what a segmented row says and a chip row does not.
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        StatsPeriod.entries.forEachIndexed { index, entry ->
            SegmentedButton(
                selected = entry == period,
                onClick = { onPeriod(entry) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = StatsPeriod.entries.size),
                label = { Text(stringResource(entry.label()), maxLines = 1) },
            )
        }
    }
}

/**
 * The headline, as a card people want to share: how much of their life this
 * is, in one big number.
 *
 * Hours, not minutes, past a day's worth -- "12,480 minutes" is a number
 * nobody can feel -- and days past that. Proportional figures rather than
 * tabular: equal-width digits make a large standalone number look loose.
 */
@Composable
private fun HeroCard(stats: WatchStats, period: StatsPeriod, modifier: Modifier = Modifier) {
    val hours = stats.totalMinutes / 60
    val minutes = stats.totalMinutes % 60
    val days = stats.totalMinutes / (24 * 60)
    val sharer = rememberShareCardSharer()
    val shareText = pluralStringResource(R.plurals.stats_share_text, hours.toInt(), hours)
    val shareTitle = stringResource(R.string.stats_share)

    // Three counts cannot be one plural, so each is resolved on its own and
    // the separator string joins them -- which also lets a translator reorder
    // the three without touching this file.
    val detail = stringResource(
        R.string.stats_hero_detail,
        // The counts are Long and the quantity selector takes an Int,
        // so only the selector is narrowed -- the Long is still what
        // gets formatted, and nothing in the visible number is lost.
        pluralStringResource(
            R.plurals.stats_hero_titles,
            stats.distinctTitles.toInt(),
            stats.distinctTitles),
        pluralStringResource(
            R.plurals.stats_hero_films,
            stats.totalMovieViewings.toInt(),
            stats.totalMovieViewings),
        pluralStringResource(
            R.plurals.stats_hero_episodes,
            stats.totalEpisodeViewings.toInt(),
            stats.totalEpisodeViewings),
    )
    val heroText = if (hours > 0) {
        stringResource(R.string.stats_hero_hours, hours)
    } else {
        stringResource(R.string.stats_hero_minutes, minutes)
    }
    val daysText = if (days >= 1) pluralStringResource(R.plurals.stats_hero_days, days.toInt(), days) else null
    val card = ShareCard.Stats(
        label = stringResource(R.string.stats_hero_label, stringResource(period.label())),
        hero = heroText,
        days = daysText,
        detail = detail,
        // From two days up, as the streak tiles: one day is just today.
        streak = stats.longestStreakDays.takeIf { it >= 2 }?.let {
            pluralStringResource(R.plurals.share_card_longest_streak, it, it)
        },
        genresHeading = stringResource(R.string.share_card_top_genres),
        genres = stats.byGenre.take(3).map { it.label },
    )

    Surface(
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
        shape = RoundedCornerShape(22.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            // Named, because "30 h" on its own could be anything: a streak, a
            // goal, a single title.
            Text(
                text = stringResource(R.string.stats_hero_label, stringResource(period.label())).uppercase(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = heroText,
                style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Black,
                modifier = Modifier.padding(top = 4.dp),
            )
            daysText?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (hours > 0) {
                FilledTonalButton(
                    // A story-sized image with the text alongside (#257).
                    onClick = { sharer.share(card, shareText) },
                    enabled = !sharer.busy,
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    if (sharer.busy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Text(shareTitle, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun Streaks(stats: WatchStats, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                value = stats.currentStreakDays.toString(),
                label = stringResource(R.string.stats_current_streak),
                modifier = Modifier.weight(1f),
            )
            StatTile(
                value = stats.longestStreakDays.toString(),
                label = stringResource(R.string.stats_longest_streak),
                modifier = Modifier.weight(1f),
            )
        }
    }
    Text(
        text = stringResource(R.string.stats_streak_rule),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/**
 * Every day of the last 26 weeks, darker where more was watched.
 *
 * One hue in four steps of opacity, so it reads in both themes and without
 * colour vision: the steps differ in lightness. TalkBack gets one sentence
 * instead of 182 cells.
 */
@Composable
private fun ActivityGrid(byDay: List<DayBucket>, modifier: Modifier = Modifier) {
    val firstDay = remember { WeekFields.of(Locale.getDefault()).firstDayOfWeek }
    // Keyed on today too, so a screen left open past midnight moves on.
    val today = LocalDate.now()
    val columns = remember(byDay, today) { DailyActivity.columns(byDay, today, firstDay) }
    val summary = stringResource(
        R.string.cd_stats_activity,
        DailyActivity.activeDays(columns),
        DailyActivity.totalDays(columns),
    )
    val empty = MaterialTheme.colorScheme.surfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val levels = listOf(empty, accent.copy(alpha = 0.35f), accent.copy(alpha = 0.65f), accent)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Bottom) {
            SectionHeading(stringResource(R.string.stats_activity_title), Modifier.weight(1f))
            Text(
                text = stringResource(R.string.stats_activity_span),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clearAndSetSemantics { contentDescription = summary },
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            columns.forEach { week ->
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    week.forEach { cell ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (cell.day == null) Color.Transparent else levels[cell.level]),
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.stats_activity_less),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            levels.forEach { colour ->
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colour),
                )
            }
            Text(
                text = stringResource(R.string.stats_activity_more),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Anime on its own (#263): its hours, and its share of all the period's watching. */
@Composable
private fun AnimeTiles(anime: Bucket, totalMinutes: Long) {
    SectionHeading(stringResource(R.string.stats_anime), Modifier.padding(top = 32.dp))
    val fraction = if (totalMinutes > 0) anime.minutes.toDouble() / totalMinutes else 0.0
    // In the locale's own form ("34 %", "34%"); a sliver still shows as one.
    val share = if (fraction > 0 && fraction < 0.01) {
        stringResource(R.string.stats_anime_share_sliver, NumberFormat.getPercentInstance().format(0.01))
    } else {
        NumberFormat.getPercentInstance().format(fraction)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        StatTile(
            value = stringResource(R.string.stats_hours, anime.minutes / 60),
            label = pluralStringResource(R.plurals.stats_anime_viewings, anime.viewings.toInt(), anime.viewings),
            modifier = Modifier.weight(1f),
        )
        StatTile(
            value = share,
            label = stringResource(R.string.stats_anime_share),
            modifier = Modifier.weight(1f),
        )
    }
}

/** A number is the chart, where there is only one number. */
@Composable
private fun StatTile(value: String, label: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier,
    ) {
        // One stop for TalkBack: "34 %, of your watch time", not two.
        Column(modifier = Modifier.padding(16.dp).semantics(mergeDescendants = true) {}) {
            Text(text = value, style = MaterialTheme.typography.headlineMedium)
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A ranked list with a proportion bar, not another palette.
 *
 * Genres and services are identities, and giving each a colour would spend
 * eight hues saying what the order already says.
 */
@Composable
private fun Breakdown(heading: String, buckets: List<Bucket>) {
    if (buckets.isEmpty()) return
    val peak = buckets.maxOf { it.minutes }.coerceAtLeast(1)

    SectionHeading(heading, Modifier.padding(top = 32.dp))
    buckets.forEach { bucket ->
        Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = bucket.label,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.stats_hours, bucket.minutes / 60),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ProportionBar(fraction = bucket.minutes.toFloat() / peak)
        }
    }
}

/**
 * A plain filled bar: this bucket's share of the largest one.
 *
 * Not a LinearProgressIndicator. Material 3's indicator draws a stop dot and a
 * gap at the end of its track, which made these read as progress towards
 * something -- and a genre is not 40% finished.
 *
 * Decorative to a screen reader: the bar is a picture of the figure beside
 * it, and has no semantics of its own to stop on.
 */
@Composable
private fun ProportionBar(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .height(6.dp)
            .clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(MaterialTheme.shapes.extraSmall)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(text = text, style = MaterialTheme.typography.titleMedium, modifier = modifier)
}

private fun StatsPeriod.label(): Int = when (this) {
    StatsPeriod.MONTH -> R.string.stats_period_month
    StatsPeriod.YEAR -> R.string.stats_period_year
    StatsPeriod.ALL_TIME -> R.string.stats_period_all
}
