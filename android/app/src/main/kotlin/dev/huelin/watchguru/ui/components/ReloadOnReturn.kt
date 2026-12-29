package dev.huelin.watchguru.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Calls [reload] each time the screen comes back into view, from another
 * screen or another app, and not the first time.
 *
 * Whether it has been seen is saved with the screen: while another one covers
 * it, a screen is not composed at all, and anything merely remembered starts
 * over, so that every return looked like the first time (#555).
 */
@Composable
internal fun ReloadOnReturn(reload: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentReload by rememberUpdatedState(reload)
    var seen by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        // A new observer is told at once about a screen that is already in
        // view: a list row scrolled back in, say. That is not a return.
        var catchingUp = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (seen && !catchingUp) currentReload()
                seen = true
                catchingUp = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}
