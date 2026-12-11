package dev.huelin.watchguru.analytics

import android.content.Context
import android.os.Bundle
import com.google.android.ump.ConsentInformation
import com.google.android.ump.UserMessagingPlatform
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.data.UsageEvent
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
) {
    private val firebase: FirebaseAnalytics? by lazy {
        if (FirebaseApp.getApps(context).isEmpty()) null else FirebaseAnalytics.getInstance(context)
    }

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

    fun log(event: UsageEvent) {
        firebase?.logEvent(event.eventName, null)
    }

    /**
     * A share card handed to the share sheet (#257). The kind of card is the
     * only detail: never which title, or whose favourites.
     */
    fun sharedCard(kind: String) {
        firebase?.logEvent("share_card", Bundle().apply { putString("card_type", kind) })
    }

    /** Google's standard login event; the method is the only detail. */
    fun signedIn(method: String) {
        firebase?.logEvent(
            FirebaseAnalytics.Event.LOGIN,
            Bundle().apply { putString(FirebaseAnalytics.Param.METHOD, method) },
        )
    }

    /**
     * Forgets this install's analytics id on sign-out, so on a shared phone the
     * next person's use is not counted as the previous person's.
     */
    fun signedOut() {
        firebase?.resetAnalyticsData()
    }

    private companion object {
        const val TCF_GDPR_APPLIES = "IABTCF_gdprApplies"
        const val TCF_PURPOSE_CONSENTS = "IABTCF_PurposeConsents"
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
