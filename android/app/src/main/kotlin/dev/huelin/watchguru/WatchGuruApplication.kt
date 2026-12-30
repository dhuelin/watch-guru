package dev.huelin.watchguru

import android.app.Application
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.analytics.CrashReporting
import dev.huelin.watchguru.data.ApiFailureReporter
import dev.huelin.watchguru.data.SessionEnd
import dev.huelin.watchguru.data.SessionStart
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.push.EpisodeNotifications
import dev.huelin.watchguru.widget.HomeScreenWidgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class WatchGuruApplication : Application() {

    @Inject lateinit var analytics: Analytics
    @Inject lateinit var crashReporting: CrashReporting
    @Inject lateinit var sessionEnd: Lazy<SessionEnd>
    @Inject lateinit var sessionStart: Lazy<SessionStart>
    @Inject lateinit var widgets: Lazy<HomeScreenWidgets>

    override fun onCreate() {
        super.onCreate()
        // Crash reports first, so a crash during start-up is covered (#326).
        crashReporting.apply()
        ApiFailureReporter.sink = crashReporting::recordNonFatal
        // Before any Activity: Firebase keeps the last launch's collection
        // switch, and it must not count this launch on an answer that may
        // since have been withdrawn or expired (docs/ANALYTICS.md).
        analytics.applyStoredConsent()
        analytics.setProperty(UsageEvent.UserProperty.APP_LANGUAGE, getString(R.string.content_language))
        // At every start, so its name in Android's settings follows the language.
        EpisodeNotifications.createChannel(this)
        settleSession()
    }

    /**
     * Finishes a sign-out that was cut off, or notes whose the data of the
     * session is, before a widget can find that session over.
     *
     * Also when only a widget or a notification has started the app: neither
     * may go on showing whoever signed out. Off the main thread, since the
     * session is read from the Keystore; the app's own screen does not wait
     * for this one (SignInViewModel).
     */
    private fun settleSession() {
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (sessionEnd.get().finishIfCutOff()) widgets.get().signedOut()
            } catch (e: Exception) {
                // A Keystore that fails must not end the app at every start.
                // The mark stays, and the next start tries again.
                crashReporting.recordNonFatal("signout.unfinished", 0)
            }
            // Fails with the same Keystore, and the app's screen asks again.
            runCatching { sessionStart.get().resume() }
        }
    }
}
