package dev.huelin.watchguru.ads

import android.app.Activity
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** [AdsConsent] for the composables that show a banner or the privacy row. */
@HiltViewModel
class AdsViewModel @Inject constructor(
    private val ads: AdsConsent,
) : ViewModel() {
    val state: StateFlow<AdsState> = ads.state

    fun prepare(activity: Activity) = ads.prepare(activity)

    suspend fun gather(activity: Activity) = ads.gather(activity)

    fun showPrivacyOptions(activity: Activity) = ads.showPrivacyOptions(activity)
}
