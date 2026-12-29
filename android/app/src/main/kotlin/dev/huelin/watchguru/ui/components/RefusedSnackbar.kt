package dev.huelin.watchguru.ui.components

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
 * @param onTold the message has gone, by any way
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
        val result = try {
            haptics.refuse()
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(
                message = message,
                actionLabel = retry,
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
        } finally {
            onTold(refused)
        }
        // After it counts as told, so that a second refusal is news again.
        if (result == SnackbarResult.ActionPerformed) refused.retry()
    }
}
