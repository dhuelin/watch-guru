package dev.huelin.watchguru.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.StarHalf
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.LibraryEntry
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

/**
 * The sheet after "Mark ... watched": what was logged, the streak it kept
 * going, a rating, and the next episode one tap away.
 *
 * The moment after finishing an episode is when people have an opinion and the
 * next one queued, so both are offered here rather than further down the title
 * screen. Nothing on it is required: Done, or a swipe down, leaves the log
 * exactly as the button made it.
 *
 * The rating is the series' rating, the one the library entry keeps. Ratings
 * per episode would need the server to store them; until then the sheet says
 * what it rates, so nobody thinks they scored this one episode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogSheet(
    logged: TitleDetailViewModel.LoggedEpisode,
    titleName: String,
    entry: LibraryEntry?,
    nextCode: String?,
    nextName: String?,
    busy: Boolean,
    onRating: (Long, Int?) -> Unit,
    onMarkNext: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            Header(logged, titleName)
            logged.streak?.takeIf { it.current >= 2 }?.let { StreakLine(it) }
            entry?.let { RatingBlock(it, busy, onRating) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = if (nextCode == null) Modifier.weight(1f) else Modifier,
                ) { Text(stringResource(R.string.action_done)) }
                if (nextCode != null) {
                    Button(onClick = onMarkNext, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (nextName != null) {
                                stringResource(R.string.log_next, nextCode, nextName)
                            } else {
                                stringResource(R.string.cd_mark_episode_watched, nextCode)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(logged: TitleDetailViewModel.LoggedEpisode, titleName: String) {
    val time = logged.watchedAt.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = logged.code?.let { stringResource(R.string.log_watched_code, it) }
                    ?: stringResource(R.string.log_watched),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        logged.name?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.log_when, titleName, time),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (logged.queued) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Icon(
                    Icons.Filled.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.log_queued),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

/**
 * "6-day streak. Your best is 9 days." Only from two days: a one-day streak is
 * just today, and congratulating it would be noise.
 */
@Composable
private fun StreakLine(streak: TitleDetailViewModel.LoggedEpisode.Streak) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.tertiaryContainer),
        ) {
            Icon(
                Icons.Filled.LocalFireDepartment,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(
                text = pluralStringResource(R.plurals.log_streak, streak.current, streak.current),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = if (streak.current >= streak.longest) {
                    stringResource(R.string.log_streak_longest)
                } else {
                    pluralStringResource(R.plurals.log_streak_best, streak.longest, streak.longest)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Five stars holding the ten-point scale: the left half of a star is the odd
 * number, the whole star the even one, as rating apps people already know do
 * it. Tapping the current value again takes the rating back.
 */
@Composable
private fun RatingBlock(entry: LibraryEntry, busy: Boolean, onRating: (Long, Int?) -> Unit) {
    val current = entry.rating?.roundToInt()
    val label = stringResource(R.string.cd_your_rating)
    val value = current?.let { stringResource(R.string.log_rating_spoken, it) }
        ?: stringResource(R.string.library_not_rated)

    fun pick(picked: Int?, toggles: Boolean = true) {
        if (busy) return
        val next = if (toggles && picked == current) null else picked
        if (next != current) onRating(entry.itemId, next)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.log_rate_series),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = current?.let { stringResource(R.string.library_rating_value, it) }
                    ?: stringResource(R.string.library_not_rated),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.clearAndSetSemantics {
                contentDescription = label
                stateDescription = value
                progressBarRangeInfo = ProgressBarRangeInfo((current ?: 0).toFloat(), 0f..10f, steps = 9)
                setProgress { target ->
                    val rounded = target.roundToInt().coerceIn(0, 10)
                    pick(rounded.takeIf { it > 0 }, toggles = false)
                    true
                }
            },
        ) {
            for (star in 1..5) {
                val fill = ((current ?: 0) - (star - 1) * 2).coerceIn(0, 2)
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = when (fill) {
                            2 -> Icons.Filled.Star
                            1 -> Icons.AutoMirrored.Filled.StarHalf
                            else -> Icons.Filled.StarBorder
                        },
                        contentDescription = null,
                        tint = if (fill > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(36.dp),
                    )
                    Row {
                        Box(
                            Modifier
                                .width(24.dp)
                                .fillMaxHeight()
                                .clickable(enabled = !busy) { pick(star * 2 - 1) },
                        )
                        Box(
                            Modifier
                                .width(24.dp)
                                .fillMaxHeight()
                                .clickable(enabled = !busy) { pick(star * 2) },
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(R.string.log_rating_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
