package dev.huelin.watchguru.ui.notifications

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R

/**
 * Offers notifications where they would help (#422): beside the days new
 * episodes air, after an import, and once a first episode is marked. It says
 * what they are for before Android asks its own bare question.
 *
 * @param ready whether this screen has something to be notified about
 * @param snackbar says where to go when Android will not ask any more
 * @return the card, or null while there is nothing to offer, so that a list
 *   leaves no gap for it
 */
@Composable
fun notificationAskCard(
    ready: Boolean,
    snackbar: SnackbarHostState,
    viewModel: NotificationAskViewModel = hiltViewModel(),
): (@Composable (Modifier) -> Unit)? {
    val permission = rememberNotificationPermission(snackbar, viewModel)
    val offer by viewModel.offer.collectAsStateWithLifecycle()
    LaunchedEffect(ready, permission.allowed) { if (ready && !permission.allowed) viewModel.look() }
    // One no is enough; Settings has the way back.
    LaunchedEffect(permission.denied) { if (permission.denied) viewModel.close() }
    if (!ready || !offer || permission.allowed || viewModel.closed()) return null
    return { modifier -> NotificationAskCard(onAllow = { permission.ask() }, onClose = viewModel::close, modifier) }
}

/**
 * The state of a list that begins with [card]. The card comes once the server
 * has been asked, and a list keeps its place by the rows on screen: at the top,
 * where nobody has scrolled yet, it would come in above the edge, unseen.
 */
@Composable
fun rememberListStateBelow(card: (@Composable (Modifier) -> Unit)?): LazyListState {
    val state = rememberLazyListState()
    val had = remember { booleanArrayOf(card != null) }
    val has = card != null
    SideEffect {
        if (has && !had[0] && !state.canScrollBackward) state.requestScrollToItem(0)
        had[0] = has
    }
    return state
}

@Composable
private fun NotificationAskCard(onAllow: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    // The look of the gesture tips (GestureTipCard), with an answer to give.
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.notifications_card_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.notifications_card_message),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 2.dp),
            )
            // Wraps rather than squeezes: these are long in German and French.
            FlowRow {
                TextButton(onClick = onAllow) { Text(stringResource(R.string.action_allow_notifications)) }
                TextButton(onClick = onClose) { Text(stringResource(R.string.action_not_now)) }
            }
        }
    }
}
