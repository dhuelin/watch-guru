package dev.huelin.watchguru.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.api.models.WatchStats
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.ViewingReview
import dev.huelin.watchguru.ui.components.reviewHeard
import dev.huelin.watchguru.ui.theme.card
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToLong

/** OpenType feature for figures of equal width, so the tiles' numbers line up. */
private const val TABULAR_DIGITS = "tnum"

/**
 * Four figures under the profile header: what has been watched, and the
 * streak, so the profile says something about the person before the settings
 * start. The whole strip opens the statistics.
 */
@Composable
fun ProfileStatsStrip(stats: WatchStats, onOpenStats: () -> Unit) {
    val numbers = NumberFormat.getIntegerInstance()
    // Hours over the last twelve months rather than the calendar year: in
    // January a calendar year would read as almost nothing.
    val hours = (stats.minutesLast365Days / 60.0).roundToLong()
    val tiles = listOf(
        Triple(numbers.format(stats.totalEpisodeViewings), stringResource(R.string.profile_strip_episodes), false),
        Triple(numbers.format(stats.totalMovieViewings), stringResource(R.string.profile_strip_films), false),
        Triple(stringResource(R.string.profile_strip_hours_value, numbers.format(hours)), stringResource(R.string.profile_strip_past_year), false),
        Triple(numbers.format(stats.currentStreakDays), stringResource(R.string.profile_strip_streak), stats.currentStreakDays >= 2),
    )
    val description = tiles.joinToString(", ") { "${it.first} ${it.second}" }
    val openLabel = stringResource(R.string.action_view_stats)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        // As many tiles to a row as leave room for the widest figure on one
        // line, measured rather than guessed: four on a wide phone, two,
        // or one at the largest font scales. Labels may wrap.
        val measurer = rememberTextMeasurer()
        val figureStyle = MaterialTheme.typography.titleLarge.copy(
            fontWeight = FontWeight.Bold,
            fontFeatureSettings = TABULAR_DIGITS,
        )
        val density = LocalDensity.current
        val widest = remember(tiles, figureStyle, density) {
            tiles.maxOf { measurer.measure(it.first, figureStyle).size.width }
        }
        val widestDp = with(density) { widest.toDp() } + 12.dp
        val columns = listOf(4, 2, 1).first { n -> (maxWidth - 8.dp * (n - 1)) / n >= widestDp || n == 1 }
        val rows = tiles.chunked(columns)
        StripRows(rows, description, openLabel, onOpenStats)
    }
}

@Composable
private fun StripRows(
    rows: List<List<Triple<String, String, Boolean>>>,
    description: String,
    openLabel: String,
    onOpenStats: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onOpenStats)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (value, label, accent) ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 64.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.card)
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                    ) {
                        Text(
                            text = value,
                            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = TABULAR_DIGITS),
                            fontWeight = FontWeight.Bold,
                            color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** One entry of the diary on the profile: the day as a calendar tile, then what was watched. */
@Composable
fun DiaryRow(event: WatchEventResponse, onOpenTitle: (Long) -> Unit) {
    val local = event.watchedAt.atZoneSameInstant(ZoneId.systemDefault())
    val month = local.format(DateTimeFormatter.ofPattern("MMM", LocalLocale.current.platformLocale)).uppercase(LocalLocale.current.platformLocale)
    val detail = listOfNotNull(
        event.episodeCode?.let { code -> listOfNotNull(EpisodePlace.short(code, LocalResources.current), event.episodeName).joinToString(" · ") }
            ?: stringResource(R.string.profile_diary_film),
        stringResource(R.string.social_feed_rewatch).takeIf { event.rewatch },
    ).joinToString(" · ")
    val spoken = (
        listOf(event.primaryTitle, detail.replace(" · ", ", "), local.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))) +
            reviewHeard(event) + listOfNotNull(event.note)
        ).joinToString(", ")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.social_feed_open_title)) {
                onOpenTitle(event.titleId)
            }
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clearAndSetSemantics { contentDescription = spoken },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .sizeIn(minWidth = 44.dp, minHeight = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.card)
                .padding(horizontal = 2.dp),
        ) {
            Spacer(Modifier.size(4.dp))
            Text(month, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Text(
                local.dayOfMonth.toString(),
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = TABULAR_DIGITS),
                fontWeight = FontWeight.Bold,
            )
        }
        Poster(
            url = event.posterUrl,
            title = event.primaryTitle,
            modifier = Modifier.padding(start = 12.dp).width(34.dp).clip(MaterialTheme.shapes.extraSmall),
        )
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(event.primaryTitle, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ViewingReview(event)
        }
    }
}
