package dev.huelin.watchguru.ui.plex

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.PlexAccountStatusResponse
import dev.huelin.watchguru.api.models.SyncResultResponse
import dev.huelin.watchguru.api.models.SyncRunResponse
import dev.huelin.watchguru.data.ConnectionActivity
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.UiState
import dev.huelin.watchguru.ui.components.WatchlistSyncProvider
import dev.huelin.watchguru.ui.components.WatchlistSyncSection
import dev.huelin.watchguru.ui.components.contentOrNull
import dev.huelin.watchguru.ui.words

/**
 * Connecting Plex.
 *
 * Signing in leads, because it works for everybody; the webhook, which is
 * instant but needs Plex Pass, is one tap further in. The sign-in opens in the
 * browser so the user can see the address bar says plex.tv before typing a
 * password there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlexAccountScreen(
    onBack: () -> Unit,
    onUseWebhook: () -> Unit,
    viewModel: PlexAccountViewModel = hiltViewModel(),
) {
    val state by viewModel.status.collectAsStateWithLifecycle()
    val authorizeUrl by viewModel.authorizeUrl.collectAsStateWithLifecycle()
    val lastSync by viewModel.lastSync.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val watchlistSyncPending by viewModel.watchlistSyncPending.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val noBrowser = stringResource(R.string.plex_no_browser)
    val errorText = error?.let { stringResource(it) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.load() }
    // Following a running sync is for while the screen is seen; coming back
    // reloads, which picks it up again.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.stopFollowing() }

    LaunchedEffect(authorizeUrl) {
        val url = authorizeUrl ?: return@LaunchedEffect
        viewModel.authorizeUrlOpened()
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            snackbarHostState.showSnackbar(noBrowser)
        }
    }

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
                title = { Text(stringResource(R.string.title_plex)) },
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

            else -> PlexContent(
                status = current.contentOrNull(),
                lastSync = lastSync,
                busy = busy,
                watchlistSyncPending = watchlistSyncPending,
                onWatchlistSync = viewModel::setWatchlistSync,
                onSignIn = viewModel::signIn,
                onSync = { viewModel.syncNow() },
                onFullSync = { viewModel.syncNow(full = true) },
                onDisconnect = viewModel::disconnect,
                onUseWebhook = onUseWebhook,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

@Composable
private fun PlexContent(
    status: PlexAccountStatusResponse?,
    lastSync: SyncResultResponse?,
    busy: Boolean,
    watchlistSyncPending: Boolean?,
    onWatchlistSync: (Boolean) -> Unit,
    onSignIn: () -> Unit,
    onSync: () -> Unit,
    onFullSync: () -> Unit,
    onDisconnect: () -> Unit,
    onUseWebhook: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val connected = status?.connected == true
    // An expired sign-in is still a link, but the way forward is signing in
    // again, which replaces it, so that is what is offered.
    val usable = connected && status.signInExpired != true
    var confirmingFullSync by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.plex_explainer),
            style = MaterialTheme.typography.bodyMedium,
        )

        if (status != null) {
            StatusLine(status = status, modifier = Modifier.padding(top = 16.dp))
        }

        val running = status?.syncInProgress()
        // The history run shows its progress; the Watchlist sync after it
        // has only the spinner by Sync now.
        val watchlistRunning = running == null && status?.watchlistSync?.running == true
        val syncing = running != null || watchlistRunning
        if (running != null) {
            SyncProgress(run = running, modifier = Modifier.padding(top = 12.dp))
        }

        if (lastSync != null) {
            LastSync(result = lastSync, modifier = Modifier.padding(top = 12.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 16.dp),
        ) {
            if (usable) {
                Button(onClick = onSync, enabled = !busy && !syncing) {
                    Text(stringResource(R.string.action_trakt_sync))
                }
            } else {
                Button(onClick = onSignIn, enabled = !busy) {
                    Text(stringResource(R.string.action_plex_sign_in))
                }
            }
            if (busy || watchlistRunning) {
                val syncingLabel = stringResource(R.string.trakt_watchlist_syncing)
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(start = 12.dp)
                        .size(20.dp)
                        .then(
                            if (watchlistRunning) {
                                Modifier.semantics { contentDescription = syncingLabel }
                            } else {
                                Modifier
                            },
                        ),
                )
            }
        }
        if (usable) {
            OutlinedButton(
                onClick = { confirmingFullSync = true },
                enabled = !busy && !syncing,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text(stringResource(R.string.action_plex_full_sync))
            }
        }
        if (confirmingFullSync) {
            AlertDialog(
                onDismissRequest = { confirmingFullSync = false },
                title = { Text(stringResource(R.string.plex_full_sync_title)) },
                text = { Text(stringResource(R.string.plex_full_sync_message)) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmingFullSync = false
                        onFullSync()
                    }) { Text(stringResource(R.string.action_plex_full_sync)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmingFullSync = false }) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }
        Text(
            text = stringResource(
                if (usable) R.string.plex_schedule_note else R.string.plex_remote_access_hint,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )

        if (connected) {
            TextButton(onClick = onDisconnect, enabled = !busy) {
                Text(
                    text = stringResource(R.string.action_trakt_disconnect),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (usable && status != null) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            WatchlistSyncSection(
                sync = status.watchlistSync,
                provider = WatchlistSyncProvider.PLEX,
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
        OutlinedButton(onClick = onUseWebhook) {
            Text(stringResource(R.string.action_plex_use_webhook))
        }
        Text(
            text = stringResource(R.string.plex_webhook_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
        Text(
            text = stringResource(R.string.plex_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatusLine(status: PlexAccountStatusResponse, modifier: Modifier = Modifier) {
    val health = ConnectionActivity.health(status.connected, status.account)
    val lastSyncAt = status.account?.lastSyncAt
    val accountName = status.account?.accountLabel?.takeIf { status.connected }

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
                    waiting = stringResource(R.string.plex_waiting),
                ).words(),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (accountName != null) {
                Text(
                    text = stringResource(R.string.plex_signed_in_as, accountName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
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
 * A sync under way: how much of the history it has read, and what it has
 * recorded so far. Indeterminate until the server knows how much there is.
 */
@Composable
private fun SyncProgress(run: SyncRunResponse, modifier: Modifier = Modifier) {
    val fraction = run.progressFraction()
    val total = run.itemsTotal
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.plex_sync_running),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }
        Text(
            text = if (total != null && total > 0) {
                stringResource(
                    R.string.plex_sync_progress,
                    minOf(run.itemsProcessed ?: 0, total),
                    total,
                    run.itemsImported,
                )
            } else {
                pluralStringResource(
                    R.plurals.trakt_sync_result,
                    run.itemsImported,
                    run.itemsImported,
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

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
