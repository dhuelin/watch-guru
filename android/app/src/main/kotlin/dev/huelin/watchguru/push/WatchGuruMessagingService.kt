package dev.huelin.watchguru.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import dev.huelin.watchguru.data.DeviceRegistrar
import dev.huelin.watchguru.data.TokenStore
import dev.huelin.watchguru.widget.WidgetArtwork
import dev.huelin.watchguru.widget.WidgetRefreshWorker
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Receives what the backend sends (#422). Firebase calls each of these on a
 * worker thread and keeps the process alive until it returns, for about
 * twenty seconds, which is why they block.
 */
@AndroidEntryPoint
class WatchGuruMessagingService : FirebaseMessagingService() {

    @Inject lateinit var devices: DeviceRegistrar
    @Inject lateinit var tokens: TokenStore

    override fun onMessageReceived(message: RemoteMessage) {
        // Sent for somebody who has signed out where the backend could not be
        // told: what one person watches is not for whoever holds the phone now.
        if (!mayShow()) return
        val news = EpisodeNews.from(message.data) ?: return
        val still = runBlocking {
            withTimeoutOrNull(STILL_TIMEOUT_MS) {
                WidgetArtwork.load(this@WatchGuruMessagingService, news.imageUrl, still = true)
            }
        }
        // Asked again: the picture takes a while, and signing out has cleared
        // what was shown by then.
        if (!mayShow()) return
        EpisodeNotifications.show(this, news, still)
        // Up Next and Coming Up have changed with it. As a job of its own,
        // because this process may be gone a moment after this returns.
        WidgetRefreshWorker.refreshSoon(this)
    }

    private fun mayShow() = !tokens.signingOut && tokens.tokens() != null && devices.registered

    override fun onRegistered(installationId: String) {
        if (tokens.tokens() == null) return
        runBlocking { withTimeoutOrNull(MOVED_TIMEOUT_MS) { devices.moved(installationId) } }
    }

    private companion object {
        const val STILL_TIMEOUT_MS = 8_000L
        const val MOVED_TIMEOUT_MS = 15_000L
    }
}
