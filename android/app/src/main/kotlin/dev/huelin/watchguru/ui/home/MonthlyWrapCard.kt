package dev.huelin.watchguru.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.MonthlyWrapResponse
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.share.ShareCard
import dev.huelin.watchguru.ui.share.rememberShareCardSharer
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/**
 * Last month in one card on Up Next (#257): in the first week of a month,
 * how much was watched and the three titles it went to, to share as a
 * story. Hidden per month.
 */
@Composable
fun MonthlyWrapCard(wrap: MonthlyWrapResponse, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val sharer = rememberShareCardSharer()
    val month = monthName(wrap, LocalConfiguration.current.locales[0])
    val hero = if (wrap.minutes >= 60) {
        stringResource(R.string.stats_hero_hours, wrap.minutes / 60)
    } else {
        stringResource(R.string.stats_hero_minutes, wrap.minutes)
    }
    val detail = stringResource(
        R.string.stats_hero_detail,
        pluralStringResource(R.plurals.stats_hero_titles, wrap.titles.toInt(), wrap.titles),
        pluralStringResource(R.plurals.stats_hero_films, wrap.films.toInt(), wrap.films),
        pluralStringResource(R.plurals.stats_hero_episodes, wrap.episodes.toInt(), wrap.episodes),
    )
    // "My", not the card's "Your": the sharer is speaking.
    val card = ShareCard.MonthlyWrap(
        heading = stringResource(R.string.wrap_share_heading, month),
        hero = hero,
        detail = detail,
        topHeading = stringResource(R.string.stats_top_titles),
        titles = wrap.topTitles.map { ShareCard.Poster(it.title, it.posterUrl) },
    )
    val message = stringResource(R.string.wrap_share_message, month)

    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
        shape = RoundedCornerShape(22.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.wrap_title, month),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.wrap_hide))
                }
            }
            Text(text = hero, fontSize = 40.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 16.dp),
            )
            if (wrap.topTitles.isNotEmpty()) {
                val names = wrap.topTitles.joinToString(", ") { it.title }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(top = 12.dp).clearAndSetSemantics { contentDescription = names },
                ) {
                    wrap.topTitles.forEach { Poster(url = it.posterUrl, title = it.title, modifier = Modifier.width(64.dp)) }
                }
            }
            FilledTonalButton(
                onClick = { sharer.share(card, message) },
                enabled = !sharer.busy,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    // The image takes a moment: posters first, then the drawing.
                    if (sharer.busy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Share, contentDescription = null)
                    }
                }
                Text(stringResource(R.string.stats_share), modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/**
 * "November", in the language the app's strings are in (not the device
 * default, which may have no catalogue); standalone, as a heading.
 */
private fun monthName(wrap: MonthlyWrapResponse, locale: Locale): String =
    YearMonth.of(wrap.year, wrap.month).month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
