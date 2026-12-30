package dev.huelin.watchguru.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.SearchOff
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.rememberUsageLog
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.UsageEvent

/**
 * A state that fills the screen: empty, or failed.
 *
 * Marked as a live region so TalkBack announces it when it replaces a list --
 * otherwise a screen that silently becomes empty says nothing at all.
 */
@Composable
fun FullScreenMessage(
    icon: ImageVector,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondActionLabel: String? = null,
    onSecondAction: (() -> Unit)? = null,
    verticalArrangement: Arrangement.Vertical = Arrangement.Center,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = verticalArrangement,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.padding(top = 8.dp)) {
                Text(actionLabel)
            }
        }
        if (secondActionLabel != null && onSecondAction != null) {
            TextButton(onClick = onSecondAction) {
                Text(secondActionLabel)
            }
        }
    }
}

/**
 * Renders a failure as something the user can act on.
 *
 * The distinction the backend works hard to preserve is honoured here: an
 * unreachable TMDB is not an outage, because the user's own library is still
 * current. Telling someone their data is gone when it is not is the worst
 * available answer.
 *
 * @param verticalArrangement [Arrangement.Top] on a screen with a text field,
 *   where the keyboard would otherwise cover a centred Retry button.
 */
@Composable
fun ErrorView(
    failure: ApiResult.Failure,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    verticalArrangement: Arrangement.Vertical = Arrangement.Center,
) {
    val icon = when (failure) {
        is ApiResult.Failure.Offline, is ApiResult.Failure.Upstream -> Icons.Outlined.CloudOff
        is ApiResult.Failure.NotFound -> Icons.Outlined.SearchOff
        is ApiResult.Failure.Unauthorised, is ApiResult.Failure.Unexpected -> Icons.Outlined.ErrorOutline
    }

    // A screen that could not load. "Not available" is an answer, not an
    // error, so it is not counted.
    val count = rememberUsageLog()
    LaunchedEffect(failure) {
        if (failure !is ApiResult.Failure.NotFound) count(UsageEvent.errorShown(UsageEvent.ErrorArea.NETWORK))
    }

    FullScreenMessage(
        icon = icon,
        message = failureMessage(failure),
        modifier = modifier,
        actionLabel = onRetry?.let { stringResource(R.string.action_retry) },
        onAction = onRetry,
        verticalArrangement = verticalArrangement,
    )
}

/**
 * What to tell the user about a failure.
 *
 * Separate from [ErrorView] because not every failure gets a whole screen: a
 * change that could not be saved is reported where the user made it, and the
 * wording should not drift between the two places.
 */
@Composable
fun failureMessage(failure: ApiResult.Failure): String = when (failure) {
    is ApiResult.Failure.Offline -> stringResource(R.string.error_offline)
    is ApiResult.Failure.Upstream -> stringResource(R.string.error_provider_down)
    is ApiResult.Failure.NotFound -> stringResource(R.string.error_not_found)
    is ApiResult.Failure.Unauthorised -> stringResource(R.string.error_session)
    // A status of 500 and up means our own server answered and failed, which
    // is worth telling apart from "no connection": retrying in a moment may
    // help, and checking the Wi-Fi will not. Anything else -- a response that
    // would not decode, an unexpected 4xx -- has no better description than
    // the generic one.
    is ApiResult.Failure.Unexpected ->
        if ((failure.status ?: 0) >= 500) {
            stringResource(R.string.error_server)
        } else {
            stringResource(R.string.error_generic)
        }
}
