package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
 * The pull only registers over scrollable content, so a screen's empty and
 * error states go inside [PullScrollable] to be pullable too, as on iOS.
 */
@Composable
fun PullToRefresh(
    state: UiState<*>,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) = PullToRefresh(
    busy = state is UiState.Loading || state is UiState.Refreshing,
    onRefresh = onRefresh,
    modifier = modifier,
    content = content,
)

/** The same, for a screen whose load is more than one [UiState] (Friends). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullToRefresh(
    busy: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    // Not saveable: after process death the new view model is on its first
    // load, which shows the skeleton, not a pull.
    var pulled by remember { mutableStateOf(false) }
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

/**
 * A full-screen state (empty, error) that a pull can still grab: it fills
 * the space and scrolls, which it never needs to, so the pull reaches
 * [PullToRefresh]. The empty Up Next right after starting a show on another
 * device is the case this is for.
 */
@Composable
fun PullScrollable(content: @Composable () -> Unit) {
    // The height is passed down explicitly: inside a vertical scroll the
    // content would get unbounded height and lose its centring. As the least
    // it gets, not all of it: on a phone held sideways, or with large text, a
    // message with a button is taller than what is left, and scrolls (#416).
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().heightIn(min = height), propagateMinConstraints = true) { content() }
        }
    }
}
