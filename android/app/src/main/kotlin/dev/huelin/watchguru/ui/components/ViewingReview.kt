package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.WatchEventResponse
import dev.huelin.watchguru.ui.detail.MOODS

/** The mood's emoji and label; null for none, and for one this app does not know. */
private fun moodOf(event: WatchEventResponse): Pair<String, Int>? =
    MOODS.firstOrNull { (mood, _) -> mood.name == event.mood?.name }?.second

/** The rating and the mood as TalkBack says them; empty where neither was given. */
@Composable
fun reviewHeard(event: WatchEventResponse): List<String> = listOfNotNull(
    event.rating?.let { stringResource(R.string.log_rating_spoken, it) },
    moodOf(event)?.let { (_, label) -> stringResource(label) },
)

/**
 * What was said about one viewing on the log sheet, read back in the history
 * and the diary (#456): the rating and the mood on one line, the note under
 * them. Nothing where nothing was said. Two rows of the column it sits in.
 */
@Composable
fun ViewingReview(event: WatchEventResponse) {
    val mood = moodOf(event)
    val heard = reviewHeard(event)
    if (heard.isNotEmpty()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.clearAndSetSemantics { contentDescription = heard.joinToString(", ") },
        ) {
            event.rating?.let { rating ->
                // The accent, as on the sheet: their own opinion, not TMDB's.
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.library_rating_value, rating),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            mood?.let { (emoji, label) ->
                Text(
                    text = stringResource(R.string.mood_chip, emoji, stringResource(label)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    event.note?.let { note ->
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
