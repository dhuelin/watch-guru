package dev.huelin.watchguru

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.analytics.Analytics
import dev.huelin.watchguru.data.UsageEvent
import javax.inject.Inject

@HiltAndroidApp
class WatchGuruApplication : Application() {

    @Inject lateinit var analytics: Analytics

    override fun onCreate() {
        super.onCreate()
        // Before any Activity: Firebase keeps the last launch's collection
        // switch, and it must not count this launch on an answer that may
        // since have been withdrawn or expired (docs/ANALYTICS.md).
        analytics.applyStoredConsent()
        analytics.setProperty(UsageEvent.UserProperty.APP_LANGUAGE, getString(R.string.content_language))
    }
}
