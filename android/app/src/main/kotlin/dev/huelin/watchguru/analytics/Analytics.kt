package dev.huelin.watchguru.analytics

import android.content.Context
import android.os.Bundle
import com.google.android.ump.ConsentInformation
import com.google.android.ump.UserMessagingPlatform
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.data.UsageEvent
import dev.huelin.watchguru.data.UsageReporter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Google Analytics for Firebase, behind the consent the ads already ask for
 * (docs/ANALYTICS.md).
 *
 * Collection starts switched off (AndroidManifest.xml). Firebase remembers
 * the last [applyConsent] across launches, so [applyStoredConsent] runs as the
 * process starts, from the answer UMP stored last time, before any screen can
 * be counted; [applyConsent] runs again once this launch's consent step has
 * settled. A person in the EEA who has not answered is never counted.
 *
 * Ad storage, ad user data and ad personalisation stay denied for everyone:
 * Analytics here measures the app and is never linked to advertising.
 *
 * Every call is a no-op when Firebase is not configured, which is every debug
 * build: the google-services.json lives in src/release only, so testing never
 * pollutes the numbers.
 */
@Singleton
class Analytics @Inject constructor(
    @ApplicationContext private val context: Context,
) : UsageReporter {
    private val firebase: FirebaseAnalytics? by lazy {
        if (FirebaseApp.getApps(context).isEmpty()) null else FirebaseAnalytics.getInstance(context)
    }

    /** Guards [allowed], [waiting] and [properties]. */
    private val lock = Any()

    /** What the last [applyConsent] decided. */
    private var allowed = false

    /** Whether that was a person's answer, or the word that none is needed. */
    private var answered = false

    /** Whether usage statistics are being collected now, for Diagnostics (#323). */
    val isCollecting: Boolean get() = synchronized(lock) { allowed }

    /**
     * Events from before this launch's consent step has answered, sent once
     * it allows them and dropped if it does not ([logOnceConsented]).
     */
    private val waiting = mutableListOf<UsageEvent>()

    /**
     * The user properties set this launch. A reset (consent withdrawn, then
     * given again) clears Firebase's copy, so they are set again from here.
     */
    private val properties = mutableMapOf<UsageEvent.UserProperty, String>()

    /**
     * From the answer UMP kept from the last launch, before anything can be
     * logged (WatchGuruApplication). Covers signed-out launches too, which
     * never reach this launch's consent step.
     */
    fun applyStoredConsent() {
        if (firebase == null) return
        applyConsent(UserMessagingPlatform.getConsentInformation(context))
    }

    /**
     * Turns collection on or off from UMP's answer. Called after every consent
     * update, including a change made from Profile's privacy options, so a
     * withdrawal stops collection at once rather than at the next launch.
     */
    fun applyConsent(consent: ConsentInformation) {
        val analytics = firebase ?: return
        // Where UMP keeps the IAB TCF answers: the app's default preferences.
        val tcf = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
        val allowed = AnalyticsConsent.allows(
            status = when (consent.consentStatus) {
                ConsentInformation.ConsentStatus.NOT_REQUIRED -> AnalyticsConsent.Status.NOT_REQUIRED
                ConsentInformation.ConsentStatus.OBTAINED -> AnalyticsConsent.Status.OBTAINED
                ConsentInformation.ConsentStatus.REQUIRED -> AnalyticsConsent.Status.REQUIRED
                else -> AnalyticsConsent.Status.UNKNOWN
            },
            gdprApplies = if (tcf.contains(TCF_GDPR_APPLIES)) tcf.readInt(TCF_GDPR_APPLIES) else null,
            purposeConsents = tcf.getString(TCF_PURPOSE_CONSENTS, null),
        )
        val granted = if (allowed) FirebaseAnalytics.ConsentStatus.GRANTED else FirebaseAnalytics.ConsentStatus.DENIED
        analytics.setConsent(
            mapOf(
                FirebaseAnalytics.ConsentType.ANALYTICS_STORAGE to granted,
                FirebaseAnalytics.ConsentType.AD_STORAGE to FirebaseAnalytics.ConsentStatus.DENIED,
                FirebaseAnalytics.ConsentType.AD_USER_DATA to FirebaseAnalytics.ConsentStatus.DENIED,
                FirebaseAnalytics.ConsentType.AD_PERSONALIZATION to FirebaseAnalytics.ConsentStatus.DENIED,
            ),
        )
        analytics.setAnalyticsCollectionEnabled(allowed)
        // Consent to keep an identifier on the device is gone (or was never
        // given), so the one Firebase holds goes too.
        if (!allowed) analytics.resetAnalyticsData()
        // A real answer, either way, settles what was waiting for one.
        // "Required" is not one yet: the form is about to ask.
        val unanswered = consent.consentStatus == ConsentInformation.ConsentStatus.REQUIRED ||
            consent.consentStatus == ConsentInformation.ConsentStatus.UNKNOWN
        val (settled, known) = synchronized(lock) {
            this.allowed = allowed
            answered = !unanswered
            val settled = if (!allowed && unanswered) emptyList() else waiting.toList().also { waiting.clear() }
            settled to properties.toMap()
        }
        if (!allowed) return
        known.forEach { (property, value) -> analytics.setUserProperty(property.value, value) }
        settled.forEach(::log)
    }

    /** A screen_view, named by [ScreenNames] from the route pattern. */
    fun screen(route: String?) {
        val analytics = firebase ?: return
        val name = ScreenNames.forRoute(route) ?: return
        analytics.logEvent(
            FirebaseAnalytics.Event.SCREEN_VIEW,
            Bundle().apply {
                putString(FirebaseAnalytics.Param.SCREEN_NAME, name)
                putString(FirebaseAnalytics.Param.SCREEN_CLASS, "MainActivity")
            },
        )
    }

    override fun log(event: UsageEvent) {
        val analytics = firebase ?: return
        analytics.logEvent(
            event.eventName,
            if (event.params.isEmpty()) null else Bundle().apply { event.params.forEach { (key, value) -> putString(key, value) } },
        )
    }

    /**
     * Logs now if consent already allows it, or holds the event until this
     * launch's consent step answers. For a sign-in: on a fresh install the
     * consent step only runs after it, so logged at once it would land while
     * collection is still off and never be counted. After a no it is dropped,
     * not kept for a change of mind later in the same launch.
     */
    fun logOnceConsented(event: UsageEvent) {
        if (firebase == null) return
        val now = synchronized(lock) { allowed.also { if (!it && !answered) waiting += event } }
        if (now) log(event)
    }

    /** `sign_up` for the sign-in that created the account, else `login`. */
    fun signedIn(method: UsageEvent.SignInMethod, newAccount: Boolean) {
        logOnceConsented(UsageEvent.signedIn(method, newAccount))
    }

    override fun setProperty(property: UsageEvent.UserProperty, value: String) {
        val analytics = firebase ?: return
        synchronized(lock) { properties[property] = value }
        analytics.setUserProperty(property.value, value)
    }

    /**
     * Records what the app just learnt about one service and sets
     * `connected_services` from everything known: none, the one service, or
     * "several". Kept on the device, so one screen's answer about Trakt does
     * not overwrite what Plex said earlier.
     */
    @Synchronized
    override fun noteConnection(service: UsageEvent.Service, connected: Boolean) {
        if (firebase == null) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val known = prefs.getStringSet(KEY_CONNECTED, emptySet()).orEmpty().toMutableSet()
        if (connected) known += service.value else known -= service.value
        prefs.edit().putStringSet(KEY_CONNECTED, known).apply()
        setProperty(
            UsageEvent.UserProperty.CONNECTED_SERVICES,
            when (known.size) {
                0 -> "none"
                1 -> known.first()
                else -> "several"
            },
        )
    }

    /**
     * Forgets this install's analytics id on sign-out, so on a shared phone the
     * next person's use is not counted as the previous person's.
     */
    fun signedOut() {
        val analytics = firebase ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_CONNECTED).apply()
        analytics.resetAnalyticsData()
        // The next person shares only the app's language with the last one.
        val language = synchronized(lock) {
            // Nor does the next person's answer speak for the last one.
            waiting.clear()
            properties.keys.retainAll(setOf(UsageEvent.UserProperty.APP_LANGUAGE))
            properties[UsageEvent.UserProperty.APP_LANGUAGE]
        }
        language?.let { analytics.setUserProperty(UsageEvent.UserProperty.APP_LANGUAGE.value, it) }
    }

    private companion object {
        const val TCF_GDPR_APPLIES = "IABTCF_gdprApplies"
        const val TCF_PURPOSE_CONSENTS = "IABTCF_PurposeConsents"
        const val PREFS = "analytics"
        const val KEY_CONNECTED = "connected_services"
    }
}

/**
 * The TCF spec says gdprApplies is an integer, and UMP writes one; a string
 * from some other consent tool would make getInt throw, which must not take
 * the app down over a statistic.
 */
private fun android.content.SharedPreferences.readInt(key: String): Int? =
    runCatching { getInt(key, -1) }.getOrNull()?.takeIf { it >= 0 }
        ?: runCatching { getString(key, null)?.toIntOrNull() }.getOrNull()
