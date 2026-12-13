package dev.huelin.watchguru.ui.trakt

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.SyncResultResponse
import dev.huelin.watchguru.api.models.SyncRunResponse
import dev.huelin.watchguru.api.models.TraktStatusResponse
import dev.huelin.watchguru.api.models.WatchlistSyncResponse
import dev.huelin.watchguru.data.ConnectionActivity
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.words

/**
 * Connecting Trakt.
 *
 * The authorisation happens in a browser rather than a web view, so the user
 * can see the address bar says trakt.tv before typing a password there. Trakt
 * sends the browser back to the app, and the view model finishes the flow on
 * resume -- see [TraktViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TraktScreen(
    onBack: () -> Unit,
    viewModel: TraktViewModel = hiltViewModel(),
) {
    val state by viewModel.status.collectAsStateWithLifecycle()
    val authorizeUrl by viewModel.authorizeUrl.collectAsStateWithLifecycle()
    val lastSync by viewModel.lastSync.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val watchlistSyncPending by viewModel.watchlistSyncPending.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val noBrowser = stringResource(R.string.trakt_no_browser)

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.load() }

    LaunchedEffect(authorizeUrl) {
        val url = authorizeUrl ?: return@LaunchedEffect
        viewModel.authorizeUrlOpened()
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            // A device with no browser at all. Rare, and silently doing
            // nothing would look like the button is broken.
            snackbarHostState.showSnackbar(noBrowser)
        }
    }

    val errorText = error?.let { stringResource(it) }

    LaunchedEffect(errorText) {
        errorText?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissError()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_trakt)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        when (val current = state) {
            is UiState.Loading -> Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) { CircularProgressIndicator() }

            is UiState.Error -> ErrorView(
                failure = current.failure,
                onRetry = viewModel::load,
                modifier = Modifier.padding(padding),
            )

            else -> TraktContent(
                status = current.contentOrNull(),
                lastSync = lastSync,
                busy = busy,
                watchlistSyncPending = watchlistSyncPending,
                onWatchlistSync = viewModel::setWatchlistSync,
                onConnect = viewModel::connect,
                onSync = viewModel::syncNow,
                onDisconnect = viewModel::disconnect,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

@Composable
private fun TraktContent(
    status: TraktStatusResponse?,
    lastSync: SyncResultResponse?,
    busy: Boolean,
    watchlistSyncPending: Boolean?,
    onWatchlistSync: (Boolean) -> Unit,
    onConnect: () -> Unit,
    onSync: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val connected = status?.connected == true

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.trakt_explainer),
            style = MaterialTheme.typography.bodyMedium,
        )

        if (status != null) {
            StatusLine(status = status, modifier = Modifier.padding(top = 16.dp))
        }

        if (lastSync != null) {
            LastSync(result = lastSync, modifier = Modifier.padding(top = 12.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 16.dp),
        ) {
            if (connected) {
                Button(onClick = onSync, enabled = !busy && status?.watchlistSync?.running != true) {
                    Text(stringResource(R.string.action_trakt_sync))
                }
            } else {
                Button(onClick = onConnect, enabled = !busy) {
                    Text(stringResource(R.string.action_trakt_connect))
                }
            }
            val running = status?.watchlistSync?.running == true
            if (busy || running) {
                val syncing = stringResource(R.string.trakt_watchlist_syncing)
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(start = 12.dp)
                        .size(20.dp)
                        .then(if (running) Modifier.semantics { contentDescription = syncing } else Modifier),
                )
            }
        }

        if (connected) {
            TextButton(onClick = onDisconnect, enabled = !busy) {
                Text(
                    text = stringResource(R.string.action_trakt_disconnect),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (connected && status != null) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            WatchlistSyncSection(
                sync = status.watchlistSync,
                pending = watchlistSyncPending,
                busy = busy,
                onChange = onWatchlistSync,
            )
        }

        val runs = status?.recentRuns.orEmpty()
        if (runs.isNotEmpty()) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            Text(
                text = stringResource(R.string.trakt_recent_syncs),
                style = MaterialTheme.typography.titleMedium,
            )
            runs.forEach { SyncRun(it) }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
        Text(
            text = stringResource(R.string.trakt_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatusLine(status: TraktStatusResponse, modifier: Modifier = Modifier) {
    val health = ConnectionActivity.health(status.connected, status.account)
    val lastSyncAt = status.account?.lastSyncAt

    Surface(
        color = when (health) {
            ConnectionActivity.Health.NEEDS_ATTENTION -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = ConnectionActivity.summary(
                    connected = status.connected,
                    account = status.account,
                    waiting = stringResource(R.string.trakt_waiting),
                ).words(),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (lastSyncAt != null) {
                Text(
                    text = stringResource(
                        R.string.trakt_last_synced,
                        relativeTime(lastSyncAt.toEpochSecond()),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * What the sync the user just asked for did.
 *
 * Named rather than counted where something could not be matched: "3 items
 * could not be matched" is not something a person can act on, and a title they
 * recognise is.
 */
@Composable
private fun LastSync(result: SyncResultResponse, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = pluralStringResource(
                R.plurals.trakt_sync_result,
                result.imported,
                result.imported,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (result.problems.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.trakt_sync_problems,
                    result.problems.joinToString(", "),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Two-way Watchlist sync with Trakt (#305): the switch, and what its last run
 * did. Off until the person turns it on, because it writes to their Trakt
 * account. The whole row toggles, with the switch as its visual only, so a
 * screen reader hears one control.
 */
@Composable
private fun WatchlistSyncSection(
    sync: WatchlistSyncResponse,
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
            if (pending == true || (sync.enabled && sync.running)) {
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
            text = stringResource(R.string.trakt_watchlist_sync_explainer),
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
                R.string.trakt_watchlist_added_here to sync.addedHere,
                R.string.trakt_watchlist_removed_here to sync.removedHere,
                R.string.trakt_watchlist_added_there to sync.addedThere,
                R.string.trakt_watchlist_removed_there to sync.removedThere,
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
                    text = stringResource(label, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val notice = sync.notice
        if (sync.enabled && notice != null) {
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
                    text = stringResource(watchlistNotice(notice)),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

private fun watchlistNotice(notice: WatchlistSyncResponse.Notice): Int = when (notice) {
    WatchlistSyncResponse.Notice.REMOVALS_HELD_BACK -> R.string.trakt_watchlist_notice_held_back
    WatchlistSyncResponse.Notice.PROVIDER_LIST_FULL -> R.string.trakt_watchlist_notice_full
    WatchlistSyncResponse.Notice.SOME_UNMATCHED -> R.string.trakt_watchlist_notice_unmatched
    WatchlistSyncResponse.Notice.FAILED -> R.string.trakt_watchlist_notice_failed
}

@Composable
private fun SyncRun(run: SyncRunResponse) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = ConnectionActivity.describe(run).words(),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = relativeTime(run.startedAt.toEpochSecond()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "2 hours ago", in the device's own language and format. */
private fun relativeTime(epochSeconds: Long): String = DateUtils.getRelativeTimeSpanString(
    epochSeconds * 1000L,
    System.currentTimeMillis(),
    DateUtils.MINUTE_IN_MILLIS,
).toString()
