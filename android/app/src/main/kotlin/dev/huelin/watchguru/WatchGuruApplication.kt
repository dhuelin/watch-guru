package dev.huelin.watchguru

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.analytics.CrashReporting
import dev.huelin.watchguru.data.ApiFailureReporter
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.push.EpisodeNotifications
import javax.inject.Inject

@HiltAndroidApp
class WatchGuruApplication : Application() {

    @Inject lateinit var analytics: Analytics
    @Inject lateinit var crashReporting: CrashReporting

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
    }
}
