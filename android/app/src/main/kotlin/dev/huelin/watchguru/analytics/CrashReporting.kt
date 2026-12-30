package dev.huelin.watchguru.analytics

import android.content.Context
import androidx.core.content.edit
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Crash reports through Firebase Crashlytics (#326, docs/ANALYTICS.md
 * "Crash reports").
 *
 * Unlike Analytics, crash reports do not wait for the ad consent: a report
 * carries the crash, the app version, the device model and OS, never an
 * account, a title or anything typed. They are on by default and the Settings
 * switch "Share crash reports" turns them off; turning it off also deletes any
 * report not yet sent.
 *
 * Collection starts off in the manifest and [apply] turns it on from the
 * stored choice as the process starts. Like Analytics, every call is a no-op
 * without Firebase, which is every debug build.
 */
@Singleton
class CrashReporting @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs = context.getSharedPreferences("crash_reporting", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val crashlytics: FirebaseCrashlytics?
        get() = if (FirebaseApp.getApps(context).isEmpty()) null else FirebaseCrashlytics.getInstance()

    /** Applies the stored choice; from WatchGuruApplication, before any Activity. */
    fun apply() {
        val crashlytics = crashlytics ?: return
        val on = _enabled.value
        crashlytics.isCrashlyticsCollectionEnabled = on
        if (!on) crashlytics.deleteUnsentReports()
    }

    fun setEnabled(on: Boolean) {
        prefs.edit { putBoolean(KEY, on) }
        _enabled.value = on
        apply()
    }

    /**
     * A failure that did not crash the app but should never happen, such as a
     * server error or a response the app could not read. Only the kind and
     * the status go out, never a message that could hold user data. For
     * `sync.lost` the number is how many queued changes were given up;
     * `signout.unfinished` and `artwork.uncleared` have none.
     */
    fun recordNonFatal(kind: String, status: Int) {
        if (!_enabled.value) return
        val crashlytics = crashlytics ?: return
        crashlytics.setCustomKey("api_kind", kind)
        crashlytics.setCustomKey("api_status", status)
        // One class per kind: Crashlytics groups Android reports by stack, so
        // a shared class would put every kind into one issue.
        val error = when (kind) {
            "api.decoding" -> UnreadableApiResponse(status)
            "sync.lost" -> QueuedChangesLost(status)
            "signout.unfinished" -> SignOutUnfinished()
            "artwork.uncleared" -> ArtworkUncleared()
            else -> ApiServerError(status)
        }
        crashlytics.recordException(error)
    }

    private class ApiServerError(status: Int) : Exception("api.server $status")
    private class UnreadableApiResponse(status: Int) : Exception("api.decoding $status")
    private class QueuedChangesLost(count: Int) : Exception("sync.lost $count")
    private class SignOutUnfinished : Exception("signout.unfinished")
    private class ArtworkUncleared : Exception("artwork.uncleared")

    private companion object {
        const val KEY = "enabled"
    }
}
