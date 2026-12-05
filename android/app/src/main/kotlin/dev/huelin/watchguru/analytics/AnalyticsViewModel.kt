package dev.huelin.watchguru.analytics

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** [Analytics] for the scaffold, which reports each screen as it is shown. */
@HiltViewModel
class AnalyticsViewModel @Inject constructor(
    private val analytics: Analytics,
) : ViewModel() {
    fun screen(route: String?) = analytics.screen(route)
}
