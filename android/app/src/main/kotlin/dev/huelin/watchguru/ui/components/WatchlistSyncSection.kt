package dev.huelin.watchguru.ui.components

import android.text.format.DateUtils
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.WatchlistSyncResponse

/** Which provider a Watchlist sync section speaks of: only the copy differs. */
enum class WatchlistSyncProvider(
    @StringRes val explainer: Int,
    @PluralsRes val addedThere: Int,
    @PluralsRes val removedThere: Int,
    @StringRes private val heldBack: Int,
    @StringRes private val full: Int,
    @StringRes private val unmatched: Int,
    @StringRes private val failed: Int,
) {
    TRAKT(
        R.string.trakt_watchlist_sync_explainer,
        R.plurals.trakt_watchlist_added_there,
        R.plurals.trakt_watchlist_removed_there,
        R.string.trakt_watchlist_notice_held_back,
        R.string.trakt_watchlist_notice_full,
        R.string.trakt_watchlist_notice_unmatched,
        R.string.trakt_watchlist_notice_failed,
    ),
    PLEX(
        R.string.plex_watchlist_sync_explainer,
        R.plurals.plex_watchlist_added_there,
        R.plurals.plex_watchlist_removed_there,
        R.string.plex_watchlist_notice_held_back,
        R.string.plex_watchlist_notice_full,
        R.string.plex_watchlist_notice_unmatched,
        R.string.plex_watchlist_notice_failed,
    ),
    ;

    /** Null for a notice this build does not know (#438): there is nothing true to say about it. */
    @StringRes
    fun notice(notice: WatchlistSyncResponse.Notice): Int? = when (notice) {
        WatchlistSyncResponse.Notice.REMOVALS_HELD_BACK -> heldBack
        WatchlistSyncResponse.Notice.PROVIDER_LIST_FULL -> full
        WatchlistSyncResponse.Notice.SOME_UNMATCHED -> unmatched
        WatchlistSyncResponse.Notice.FAILED -> failed
        WatchlistSyncResponse.Notice.unknown_default_open_api -> null
    }
}

/**
 * Two-way Watchlist sync with a provider (#305 Trakt, #307 Plex): the switch,
 * and what its last run did. Off until the person turns it on, because it
 * writes to their account there. The whole row toggles, with the switch as
 * its visual only, so a screen reader hears one control.
 *
 * @param pending the position just chosen, shown until the server answers
 */
@Composable
fun WatchlistSyncSection(
    sync: WatchlistSyncResponse,
    provider: WatchlistSyncProvider,
    pending: Boolean?,
    busy: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val checked = pending ?: sync.enabled
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = checked,
                    enabled = !busy,
                    role = Role.Switch,
                    onValueChange = onChange,
                )
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.trakt_watchlist_sync),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            if (pending == true) {
                val syncing = stringResource(R.string.trakt_watchlist_syncing)
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .size(20.dp)
                        .semantics { contentDescription = syncing },
                )
            }
            Switch(checked = checked, onCheckedChange = null, enabled = !busy)
        }
        Text(
            text = stringResource(provider.explainer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val lastSyncAt = sync.lastSyncAt
        if (sync.enabled && lastSyncAt != null) {
            Text(
                text = stringResource(
                    R.string.trakt_watchlist_synced,
                    relativeTime(lastSyncAt.toEpochSecond()),
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
            val counts = listOf(
                R.plurals.trakt_watchlist_added_here to sync.addedHere,
                R.plurals.trakt_watchlist_removed_here to sync.removedHere,
                provider.addedThere to sync.addedThere,
                provider.removedThere to sync.removedThere,
            ).filter { it.second > 0 }
            if (counts.isEmpty()) {
                Text(
                    text = stringResource(R.string.trakt_watchlist_no_changes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            counts.forEach { (label, count) ->
                Text(
                    text = pluralStringResource(label, count, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val notice = sync.notice
        val words = notice?.let(provider::notice)
        if (sync.enabled && words != null) {
            // Only a failure is an error; the others are information.
            val failed = notice == WatchlistSyncResponse.Notice.FAILED
            Surface(
                color = if (failed) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                Text(
                    text = stringResource(words),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

/** "2 hours ago", in the device's own language and format. */
private fun relativeTime(epochSeconds: Long): String = DateUtils.getRelativeTimeSpanString(
    epochSeconds * 1000L,
    System.currentTimeMillis(),
    DateUtils.MINUTE_IN_MILLIS,
).toString()
