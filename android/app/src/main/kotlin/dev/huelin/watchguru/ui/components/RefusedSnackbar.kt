package dev.huelin.watchguru.ui.components

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import dev.huelin.watchguru.R
import dev.huelin.watchguru.data.EpisodePlace

/**
 * Says that the server refused a change, with Retry (#414).
 *
 * The screen has gone back to what it was by then, and a tick that goes by
 * itself needs saying: before whatever else the snackbar was asking.
 *
 * @param onTold the message has been read, or has had its time. Not when the
 *   screen went away under it (turned, or left for another): then it is shown
 *   again on the way back.
 */
@Composable
fun RefusedSnackbar(refused: Refused?, snackbar: SnackbarHostState, onTold: (Refused) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val message = refused?.let {
        val place = it.episode?.let { code -> EpisodePlace.short(code, LocalResources.current) }
        when {
            place == null -> stringResource(R.string.change_refused)
            it.title == null -> stringResource(R.string.change_refused_episode, place)
            else -> stringResource(R.string.change_refused_episode, "${it.title} · $place")
        }
    }
    val retry = stringResource(R.string.action_retry)
    LaunchedEffect(refused) {
        if (refused == null || message == null) return@LaunchedEffect
        haptics.refuse()
        snackbar.currentSnackbarData?.dismiss()
        val result = snackbar.showSnackbar(
            message = message,
            actionLabel = retry,
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        // Told before it is tried again, so that a second refusal is news.
        onTold(refused)
        if (result == SnackbarResult.ActionPerformed) refused.retry()
    }
}

/**
 * A snackbar host that puts the button under the words when the two do not
 * fit side by side. Beside "Erneut versuchen", or at a large text size, the
 * message would be left a column a few letters wide.
 */
@Composable
fun RoomySnackbarHost(snackbar: SnackbarHostState) {
    val large = LocalDensity.current.fontScale > 1.2f
    SnackbarHost(snackbar) { data ->
        val action = data.visuals.actionLabel.orEmpty()
        Snackbar(
            snackbarData = data,
            actionOnNewLine = action.isNotEmpty() && (large || data.visuals.message.length + action.length > ONE_LINE),
        )
    }
}

/** Letters of message and button that still leave the message two lines on a small phone. */
private const val ONE_LINE = 56
