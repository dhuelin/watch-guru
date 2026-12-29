package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.ui.components.RoomySnackbarHost
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.EpisodeResponse
import dev.huelin.watchguru.data.EpisodePlace
import dev.huelin.watchguru.ui.components.Still
import dev.huelin.watchguru.ui.components.confirm
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * One episode on its own: the still, when it aired, the plot, and the
 * watched control.
 *
 * A sheet rather than a screen: it is a look at one row of the list behind
 * it, and the list should still be there, scrolled where it was, when it
 * closes.
 *
 * @param episode read live from the season list, so a mark made here shows
 *   here
 * @param posterUrl stands in for a missing still
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeDetailSheet(
    episode: EpisodeResponse,
    seriesTitle: String,
    posterUrl: String?,
    onToggleWatched: () -> Unit,
    onDismiss: () -> Unit,
    /** The screen's own sits under the sheet. */
    snackbar: SnackbarHostState,
) {
    val haptics = LocalHapticFeedback.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Never half open: the message of a refused mark is at its lower end.
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Still(
                url = episode.stillUrl,
                fallbackUrl = posterUrl,
                title = seriesTitle,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)),
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val place = EpisodePlace(episode.seasonNumber, episode.episodeNumber)
                val spoken = place.spoken(LocalResources.current)
                Text(
                    text = place.short(LocalResources.current),
                    modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                episode.name?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                facts(episode)?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (episode.aired) {
                Button(
                    onClick = {
                        if (!episode.watched) haptics.confirm()
                        onToggleWatched()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (episode.watched) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
                ) {
                    Icon(
                        imageVector = if (episode.watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        stringResource(
                            if (episode.watched) R.string.action_mark_unwatched else R.string.action_mark_watched,
                        ),
                    )
                }
            }

            if (episode.watched) {
                Text(
                    text = pluralStringResource(R.plurals.episode_watch_count, episode.watchCount, episode.watchCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val overview = episode.overview?.takeIf { it.isNotBlank() }
            Text(
                text = overview ?: stringResource(R.string.episode_no_overview),
                style = MaterialTheme.typography.bodyLarge,
                color = if (overview == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
        RoomySnackbarHost(snackbar)
    }
}

/** Air date and runtime on one line, whichever are known. */
@Composable
private fun facts(episode: EpisodeResponse): String? {
    val parts = buildList {
        val airDate = episode.airDate
        if (airDate != null) {
            val day = airDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
            add(if (episode.aired) day else stringResource(R.string.episode_airs_on, day))
        } else if (!episode.aired) {
            add(stringResource(R.string.episode_not_aired))
        }
        episode.runtimeMinutes?.takeIf { it > 0 }?.let { add(stringResource(R.string.detail_runtime_minutes, it)) }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
