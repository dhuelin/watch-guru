package dev.huelin.watchguru.ui.components

import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * A top bar that leaves as its list scrolls down and is back with the first
 * pull the other way (#463): on a phone on its side the bars left about a
 * third of the height for the list. The screen's `Scaffold` takes the
 * behaviour's `nestedScrollConnection`.
 *
 * @param showing what the screen shows, in values whose text tells them apart.
 *   When it changes the bar is back: the list starts at its top again, or what
 *   follows does not scroll at all, and nothing would bring the bar back.
 * @param pinned whether the bar stays for now: another one is in its place, or
 *   it holds a search box.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun leavingTopBar(showing: Any?, pinned: Boolean = false): TopAppBarScrollBehavior {
    val state = rememberTopAppBarState()
    // With TalkBack nobody pulls the list back to reach the bar: focus moves
    // up to it, and it has to be there.
    val stays = pinned || touchExploration()
    val staysNow by rememberUpdatedState(stays)
    // Compared with the last one, so that coming back from a title, or a turn
    // of the phone, keeps the bar as it was.
    val now = "$showing $stays"
    var before by rememberSaveable { mutableStateOf(now) }
    LaunchedEffect(now) {
        if (before != now) {
            before = now
            state.heightOffset = 0f
            state.contentOffset = 0f
        }
    }
    return TopAppBarDefaults.enterAlwaysScrollBehavior(
        state = state,
        canScroll = { !staysNow },
    )
}

/** Whether TalkBack reads what is under the finger, also when it is turned on or off meanwhile. */
@Composable
private fun touchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) } ?: return false
    var on by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        // It may have changed before the listener was there.
        on = manager.isTouchExplorationEnabled
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}
