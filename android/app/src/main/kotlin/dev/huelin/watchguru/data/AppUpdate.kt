package dev.huelin.watchguru.data

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.ads.AdsSwitch
import dev.huelin.watchguru.api.apis.AppConfigControllerApi
import dev.huelin.watchguru.api.models.AppVersionResponse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** What the app must or may do about its version (#327). */
sealed interface UpdateNeed {
    data object None : UpdateNeed
    data class Recommended(val version: String, val storeUrl: String) : UpdateNeed
    data class Required(val storeUrl: String) : UpdateNeed
}

/**
 * Whether this copy of the app is still served (#327).
 *
 * At launch and whenever the app comes back to the front (at most once an
 * hour) it reads `GET /api/v1/app-config`. Below the minimum version the app
 * shows only the update screen; below the recommended one it suggests an
 * update once per recommended version. Any failure to read the answer
 * (offline, server down) leaves the app as it is: it never locks anyone out
 * on a guess.
 */
@Singleton
class AppUpdate @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: AppConfigControllerApi,
    private val ads: AdsSwitch,
) {
    private val prefs = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)
    private val _need = MutableStateFlow<UpdateNeed>(UpdateNeed.None)

    /**
     * Whether the backend can finish an email sign-up (#213): it mails the
     * codes. Until it says so the welcome hides "Continue with email", so
     * nobody waits for a code that never comes, or meets an older backend
     * without the endpoints. Kept from the last answer.
     */
    private val _emailSignIn = MutableStateFlow(prefs.getBoolean(KEY_EMAIL_SIGN_IN, false))
    val emailSignIn: StateFlow<Boolean> = _emailSignIn.asStateFlow()
    val need: StateFlow<UpdateNeed> = _need.asStateFlow()
    @Volatile private var lastCheck = 0L
    private val checking = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Reads the versions again, unless that worked in the last hour; a failed read is retried at the next resume. */
    suspend fun checkIfDue(now: Long = System.currentTimeMillis()) {
        if (lastCheck != 0L && now - lastCheck < INTERVAL_MS) return
        if (!checking.compareAndSet(false, true)) return
        val versions = try {
            when (val result = apiCall { api.getAppConfig() }) {
                is ApiResult.Success -> {
                    // Ads only once the backend says so (#214).
                    ads.set(result.value.ads)
                    val email = result.value.emailSignIn == true
                    _emailSignIn.value = email
                    prefs.edit { putBoolean(KEY_EMAIL_SIGN_IN, email) }
                    result.value.android
                }
                else -> return
            }
        } finally {
            checking.set(false)
        }
        lastCheck = now
        _need.value = decide(
            versions = versions,
            current = BuildConfig.VERSION_NAME,
            dismissed = prefs.getString(KEY_DISMISSED, null),
            fallbackStoreUrl = "https://play.google.com/store/apps/details?id=${context.packageName}",
        )
    }

    /** "Not now": not asked again until a newer version is recommended. */
    fun dismissRecommendation() {
        (_need.value as? UpdateNeed.Recommended)?.let { prefs.edit { putString(KEY_DISMISSED, it.version) } }
        _need.value = UpdateNeed.None
    }

    companion object {
        private const val KEY_DISMISSED = "dismissed_version"
        private const val KEY_EMAIL_SIGN_IN = "email_sign_in_available"
        private const val INTERVAL_MS = 60 * 60 * 1000L

        /** The decision, apart from the network, so it can be tested. */
        fun decide(
            versions: AppVersionResponse,
            current: String,
            dismissed: String?,
            fallbackStoreUrl: String,
        ): UpdateNeed {
            val store = versions.storeUrl ?: fallbackStoreUrl
            val minimum = versions.minimumVersion
            if (minimum != null && AppVersion.isOlder(current, minimum)) return UpdateNeed.Required(store)
            val recommended = versions.recommendedVersion
            if (recommended != null && AppVersion.isOlder(current, recommended) &&
                (dismissed == null || AppVersion.isOlder(dismissed, recommended))
            ) {
                return UpdateNeed.Recommended(recommended, store)
            }
            return UpdateNeed.None
        }
    }
}

/**
 * Version numbers as `MAJOR[.MINOR[.PATCH]]`, compared number by number, so
 * 1.10 is newer than 1.9 and 1.2 equals 1.2.0. Anything after the numbers of
 * a part (a build suffix) is ignored.
 */
object AppVersion {
    fun isOlder(version: String, than: String): Boolean {
        val a = parts(version)
        val b = parts(than)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x < y
        }
        return false
    }

    private fun parts(version: String): List<Int> =
        version.split('.').map { part -> part.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
}
