package dev.huelin.watchguru.ui.components

import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * A top bar that leaves as its list scrolls down and is back with the first
 * pull the other way (#463): on a phone on its side the bars left about a
 * third of the height for the list. The screen's `Scaffold` takes the
 * behaviour's `nestedScrollConnection`.
 *
 * @param showing what the screen shows. When it changes the bar is back: the
 *   list starts at its top again, or what follows does not scroll at all, and
 *   nothing would bring the bar back.
 * @param pinned whether the bar stays for now: another one is in its place, or
 *   it holds a search box.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun leavingTopBar(showing: Any?, pinned: Boolean = false): TopAppBarScrollBehavior {
    val state = rememberTopAppBarState()
    val stays by rememberUpdatedState(pinned)
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    LaunchedEffect(showing, pinned) {
        state.heightOffset = 0f
        state.contentOffset = 0f
    }
    return TopAppBarDefaults.enterAlwaysScrollBehavior(
        state = state,
        // With TalkBack nobody pulls the list back to reach the bar: focus
        // moves up to it, and it has to be there.
        canScroll = { !stays && accessibility?.isTouchExplorationEnabled != true },
    )
}
