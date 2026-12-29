package dev.huelin.watchguru.ui.notifications

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.data.DeviceRegistrar
import dev.huelin.watchguru.data.WatchGuruRepository
import dev.huelin.watchguru.data.reachesAndroid
import dev.huelin.watchguru.data.valueOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Behind [NotificationAskCard] and [rememberNotificationPermission]. */
@HiltViewModel
class NotificationAskViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val repository: WatchGuruRepository,
    private val devices: DeviceRegistrar,
) : ViewModel() {

    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private val _offer = MutableStateFlow(false)
    /** Whether asking makes sense: the server can reach Android, and nobody has said no. */
    val offer: StateFlow<Boolean> = _offer.asStateFlow()

    private var looked = false

    /** Finds out whether to offer it; asks the server at most once per screen. */
    fun look() {
        if (looked || prefs.getBoolean(KEY_CLOSED, false)) return
        looked = true
        viewModelScope.launch {
            val settings = repository.notificationSettings().valueOrNull()
            // Offline, say: the next look asks again.
            if (settings == null) looked = false
            _offer.value = settings != null && settings.reachesAndroid && settings.enabled &&
                !prefs.getBoolean(KEY_CLOSED, false)
        }
    }

    /** "Not now", or a no to Android itself. The bell and Settings still ask. */
    fun close() {
        prefs.edit().putBoolean(KEY_CLOSED, true).apply()
        _offer.value = false
    }

    /** Whether it was closed, here or on another screen since. */
    fun closed(): Boolean = prefs.getBoolean(KEY_CLOSED, false)

    fun register() {
        viewModelScope.launch { devices.register() }
    }

    private companion object {
        // The same file as the gesture tips: this device's settings.
        const val FILE_NAME = "watch_guru_settings"
        const val KEY_CLOSED = "notification_card_closed"
    }
}
