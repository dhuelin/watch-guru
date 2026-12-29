package dev.huelin.watchguru.analytics

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.data.UsageEvent
import javax.inject.Inject

/**
 * [Analytics] for composables: the scaffold, which reports each screen as it
 * is shown, and the few taps counted where no view model of their own is
 * at hand.
 */
@HiltViewModel
class AnalyticsViewModel @Inject constructor(
    private val analytics: Analytics,
) : ViewModel() {
    fun screen(route: String?) = analytics.screen(route)

    fun log(event: UsageEvent) = analytics.log(event)
}

/** Where a composable counts a tap (docs/ANALYTICS.md); does nothing in a preview. */
@Composable
fun rememberUsageLog(): (UsageEvent) -> Unit {
    if (LocalInspectionMode.current) return {}
    val analytics: AnalyticsViewModel = hiltViewModel()
    return analytics::log
}
