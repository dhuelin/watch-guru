package dev.huelin.watchguru.ui.detail

import androidx.compose.material3.FilterChipDefaults
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.UpdateWatchlistItem

/**
 * What the user has recorded about this title.
 *
 * The detail screen could not previously say whether a title was in the library
 * at all, let alone add it -- which became a dead end the moment the search tab
 * started showing people things they had not gone looking for.
 *
 * Rating lives here rather than on the history entry because it is an opinion
 * about the thing, not about one viewing of it: rewatching a film does not give
 * you a second opinion of it, it gives you the same one again.
 */
@Composable
fun LibraryEntrySection(
    title: TitleResponse,
    adding: TitleDetailViewModel.Adding,
    onAdd: () -> Unit,
    onStatus: (Long, UpdateWatchlistItem.Status) -> Unit,
    onRating: (Long, Int?) -> Unit,
    onRemove: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.library_your_entry),
            style = MaterialTheme.typography.titleMedium,
        )

        val entry = title.library
        if (entry == null && adding != TitleDetailViewModel.Adding.NO) {
            // Where it is going, before there is an entry to change (#413):
            // it looks like the chip it becomes, and is no button yet.
            FilterChip(
                selected = true,
                enabled = false,
                onClick = {},
                colors = FilterChipDefaults.filterChipColors(
                    disabledSelectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    disabledLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ),
                label = { Text(stringResource(R.string.status_watchlist)) },
                modifier = Modifier.padding(top = 8.dp),
            )
            if (adding == TitleDetailViewModel.Adding.WAITING) {
                Text(
                    text = stringResource(R.string.log_queued),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            return@Column
        }
        if (entry == null) {
            Text(
                text = stringResource(R.string.library_not_tracked),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Button(onClick = onAdd, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(R.string.action_add_to_watchlist))
            }
            return@Column
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .horizontalScroll(rememberScrollState()),
        ) {
            // A status this build does not know (#438): said, though it cannot be chosen.
            if (entry.status == LibraryEntry.Status.unknown_default_open_api) {
                FilterChip(
                    selected = true,
                    enabled = false,
                    onClick = {},
                    colors = FilterChipDefaults.filterChipColors(
                        disabledSelectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        disabledLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                    label = { Text(stringResource(R.string.status_other)) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            Statuses.forEach { status ->
                FilterChip(
                    selected = entry.status.value == status.value,
                    onClick = { onStatus(entry.itemId, status) },
                    label = { Text(stringResource(status.label())) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }

        Box(modifier = Modifier.padding(top = 16.dp)) {
            RatingBlock(
                rating = entry.rating?.toInt(),
                busy = false,
                title = stringResource(R.string.library_your_rating),
            ) { onRating(entry.itemId, it) }
        }

        TextButton(
            onClick = { onRemove(entry.itemId) },
            modifier = Modifier.padding(top = 4.dp),
        ) {
            Text(stringResource(R.string.action_remove_from_library))
        }
    }
}

/** In the order somebody moves through them, not the order the enum declares. */
private val Statuses = listOf(
    UpdateWatchlistItem.Status.WATCHLIST,
    UpdateWatchlistItem.Status.WATCHING,
    UpdateWatchlistItem.Status.COMPLETED,
    UpdateWatchlistItem.Status.ON_HOLD,
    UpdateWatchlistItem.Status.DROPPED,
)

private fun UpdateWatchlistItem.Status.label() = when (this) {
    UpdateWatchlistItem.Status.WATCHLIST -> R.string.status_watchlist
    UpdateWatchlistItem.Status.WATCHING -> R.string.status_watching
    UpdateWatchlistItem.Status.COMPLETED -> R.string.status_completed
    UpdateWatchlistItem.Status.ON_HOLD -> R.string.status_on_hold
    UpdateWatchlistItem.Status.DROPPED -> R.string.status_dropped
    UpdateWatchlistItem.Status.unknown_default_open_api -> R.string.status_other
}
