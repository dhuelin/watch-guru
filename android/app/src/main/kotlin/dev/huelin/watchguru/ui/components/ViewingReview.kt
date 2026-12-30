package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ViewingReview(event: WatchEventResponse) {
    val mood = moodOf(event)
    val heard = reviewHeard(event)
    if (heard.isNotEmpty()) {
        // Under each other where large text leaves no room side by side.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.clearAndSetSemantics { contentDescription = heard.joinToString(", ") },
        ) {
            event.rating?.let { rating ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    // The accent, as on the sheet: their own opinion, not TMDB's.
                    Icon(
                        imageVector = Icons.Filled.Star,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        // Grows with the text beside it.
                        modifier = Modifier.size(with(LocalDensity.current) { 13.sp.toDp() }),
                    )
                    Text(
                        text = stringResource(R.string.library_rating_value, rating),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            mood?.let { (emoji, label) ->
                Text(
                    text = stringResource(R.string.mood_chip, emoji, stringResource(label)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    event.note?.let { note ->
        Text(
            // Two lines of the note, not of the breaks in it.
            text = note.lines().filter { it.isNotBlank() }.joinToString(" "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
