package dev.huelin.watchguru.ui.components

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.data.GestureTips
import dev.huelin.watchguru.data.UsageEvent
import javax.inject.Inject
import javax.inject.Singleton

/** The app's [GestureTips], kept in SharedPreferences on this device. */
@Singleton
class GestureTipStore @Inject constructor(
    @ApplicationContext context: Context,
    analytics: Analytics,
) {
    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    val tips = GestureTips(
        storage = object : GestureTips.Storage {
            override fun get(key: String): Long = prefs.getLong(key, 0L)

            override fun put(key: String, value: Long) {
                prefs.edit().putLong(key, value).apply()
            }
        },
        usage = analytics,
    )

    private companion object {
        // The same file as the appearance and layout: this device's settings.
        const val FILE_NAME = "watch_guru_settings"
    }
}

/** Hands the store to composables, which cannot be injected themselves. */
@HiltViewModel
class GestureTipViewModel @Inject constructor(store: GestureTipStore) : ViewModel() {
    val tips: GestureTips = store.tips
}

/** One tip on one visit to its screen; see [rememberGestureTip]. */
@Stable
class GestureTipState internal constructor(
    private val tip: UsageEvent.Tip,
    private val tips: GestureTips,
) {
    /** Whether the card shows now. */
    var visible by mutableStateOf(false)
        private set

    private var visited = false

    internal fun visit() {
        if (visited) return
        visited = true
        visible = tips.visit(tip)
    }

    /** The card is on screen, for the analytics. */
    internal fun shown() = tips.shown(tip)

    /** The card's close button. */
    fun close() {
        visible = false
        tips.close(tip)
    }

    /** The gesture was used, here or anywhere: the tip is no longer needed. */
    fun used() {
        visible = false
        tips.used(tip)
    }
}

/**
 * [tip] for this visit to its screen. A visit counts once [ready] is true, that
 * is once the screen has something the gesture works on: a tip about rows on
 * an empty or loading screen would teach nothing.
 */
@Composable
fun rememberGestureTip(tip: UsageEvent.Tip, ready: Boolean): GestureTipState {
    val tips = hiltViewModel<GestureTipViewModel>().tips
    val state = remember(tip, tips) { GestureTipState(tip, tips) }
    LaunchedEffect(state, ready) { if (ready) state.visit() }
    return state
}

/**
 * A one-time tip for a gesture nothing on screen shows (#336), inline above
 * what it is about, like the tips Google's own apps show in a list. Inline
 * rather than a tooltip, so it never covers the row it explains and scrolls
 * with the screen; it stays until closed or until the gesture is used.
 */
@Composable
fun GestureTipCard(
    state: GestureTipState,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = state.visible,
        modifier = modifier,
        // It arrives once the screen has loaded, so it opens and closes
        // smoothly rather than shoving the rows below.
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        LaunchedEffect(state) { state.shown() }
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = RoundedCornerShape(16.dp),
            // No live region: TalkBack reads it in order, and does the same
            // things through each row's actions rather than these gestures.
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.TipsAndUpdates,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(text = title, style = MaterialTheme.typography.titleSmall)
                    Text(text = message, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(onClick = state::close) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cd_close_tip))
                }
            }
        }
    }
}
