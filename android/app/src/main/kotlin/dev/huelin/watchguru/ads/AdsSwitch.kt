package dev.huelin.watchguru.ads

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The backend's switch for ads (#214), from `GET /api/v1/app-config`: off
 * until Watch Guru has 100 monthly active accounts. Kept from the last
 * answer, so a launch without network keeps the previous state; off before
 * any answer at all.
 */
@Singleton
class AdsSwitch @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** The backend's latest answer; absent (an older backend) means off. */
    fun set(enabled: Boolean?) {
        val on = enabled == true
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        _enabled.value = on
    }

    private companion object {
        const val FILE_NAME = "ads_switch"
        const val KEY_ENABLED = "enabled"
    }
}
