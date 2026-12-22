package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/**
 * Pull to refresh over a screen that loads through a [UiState] (#334).
 *
 * The indicator answers the pull and nothing else. The screens also refresh
 * quietly (on return, after a sync, on a timer for Up Next), and those pass
 * through [UiState.Refreshing] too; a spinner dropping in uninvited would
 * look like the app stalled. So it shows only between a pull and the end of
 * the load that pull started.
 *
 * The pull only registers over scrollable content: an empty or error screen
 * has its own retry button instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullToRefresh(
    state: UiState<*>,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    var pulled by rememberSaveable { mutableStateOf(false) }
    val busy = state is UiState.Loading || state is UiState.Refreshing
    // The view models start their load synchronously, so by the time this
    // runs a pull is already busy; when it is not, the load is over.
    LaunchedEffect(pulled, busy) { if (pulled && !busy) pulled = false }
    PullToRefreshBox(
        isRefreshing = pulled && busy,
        onRefresh = {
            pulled = true
            onRefresh()
        },
        modifier = modifier,
        content = content,
    )
}
