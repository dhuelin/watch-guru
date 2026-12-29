package dev.huelin.watchguru.ads

import android.app.Activity
import android.content.Context
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentForm
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.analytics.Analytics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the banner and the Profile screen need to know about ads.
 *
 * [canShowAds] is false until Google's consent step has run for this launch and
 * said ads may be requested, and until the SDK has started: no request is made
 * on a guess. [privacyOptionsRequired] is UMP's answer to "must this user be
 * able to change their choice later?" -- true in the EEA, the UK and
 * Switzerland, which is when Profile shows the row that reopens the form.
 */
data class AdsState(
    val canShowAds: Boolean = false,
    val privacyOptionsRequired: Boolean = false,
)

/**
 * Google's consent flow (UMP) and the start of the Mobile Ads SDK, once per
 * process.
 *
 * Consent first, then the SDK: the SDK may preload as it starts, and in a
 * consent region nothing may be requested before the user has answered. Every
 * failure path ends in "no ads this launch" rather than in a retry loop -- an
 * ad blocker, no network or a misconfigured AdMob message all look the same
 * here, and none of them is the user's problem.
 *
 * Nothing of the ads part runs until the backend switches ads on ([AdsSwitch],
 * #214): no SDK, no request. The consent form still does, because analytics
 * reads its answer.
 *
 * A singleton because consent is per app install, not per screen; the banner
 * and Profile read the same [state].
 */
@Singleton
class AdsConsent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val analytics: Analytics,
    private val adsSwitch: AdsSwitch,
) {
    private val consent: ConsentInformation = UserMessagingPlatform.getConsentInformation(context)
    private val preparing = AtomicBoolean(false)
    private val prepared = CompletableDeferred<ConsentForm?>()
    private val gathering = AtomicBoolean(false)
    private val sdkStarted = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(AdsState())

    /**
     * What the banner and Profile read. The switch is applied here, last, so
     * no ordering of the SDK's callback and a switch-off can bring the
     * banner back (#214).
     */
    val state: StateFlow<AdsState> = combine(_state, adsSwitch.enabled) { state, on ->
        state.copy(canShowAds = state.canShowAds && on)
    }.stateIn(scope, SharingStarted.Eagerly, AdsState())
    private val gathered = AtomicBoolean(false)

    init {
        // Switched on mid-launch: on to the SDK once consent is settled, no
        // new launch needed.
        scope.launch {
            adsSwitch.enabled.collect { on ->
                if (shouldStartAds(on, consent.canRequestAds(), gathered.get())) startSdk()
            }
        }
    }

    /**
     * Asks UMP for this launch's consent status without showing anything, and
     * applies it to analytics. Only the first call in a process does anything.
     *
     * Apart from [gather], so that a new account's taste setup, which comes
     * before any form (#418), is still counted where consent is not required:
     * on a first install the stored status is unknown, and analytics stays
     * off until something applies a real answer.
     */
    fun prepare(activity: Activity) {
        if (!preparing.compareAndSet(false, true)) return

        val params = ConsentRequestParameters.Builder().apply {
            // Debug builds are asked as if they were in the EEA, so the consent
            // form can be seen from anywhere. Ignored on a device that is not a
            // test device; emulators always are.
            if (BuildConfig.DEBUG) {
                setConsentDebugSettings(
                    ConsentDebugSettings.Builder(activity)
                        .setDebugGeography(ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_EEA)
                        .build(),
                )
            }
        }.build()

        consent.requestConsentInfoUpdate(
            activity,
            params,
            { statusKnown() },
            { requestError ->
                // A previous launch's answer still counts when this one cannot
                // reach Google: canRequestAds() reads it from storage.
                Log.w(TAG, "Consent status: ${requestError.message}")
                statusKnown()
            },
        )

        // Google's recommendation: a returning user who answered last time can
        // have ads while this launch's update is still in flight.
        if (adsSwitch.enabled.value && consent.canRequestAds()) startSdk()
    }

    private fun statusKnown() {
        analytics.applyConsent(consent)
        if (consent.consentStatus != ConsentInformation.ConsentStatus.REQUIRED || !consent.isConsentFormAvailable) {
            prepared.complete(null)
            return
        }
        // Fetched while the taste setup is still open, so that it appears at
        // once when its turn comes, over the activity of that moment.
        UserMessagingPlatform.loadConsentForm(
            context,
            { form -> prepared.complete(form) },
            { formError ->
                Log.w(TAG, "Consent form: ${formError.message}")
                prepared.complete(null)
            },
        )
    }

    /**
     * Shows UMP's form if the user has to answer one, once [prepare] knows.
     * Only the first call in a process does anything.
     *
     * Needs an Activity because the form is a dialog over it. Suspends until
     * the form can be shown, so that a call cancelled with its activity
     * (turned while waiting) leaves it to the next one.
     */
    suspend fun gather(activity: Activity) {
        prepare(activity)
        val form = prepared.await()
        if (!gathering.compareAndSet(false, true)) return
        if (form == null) return afterConsent()
        form.show(activity) { formError ->
            if (formError != null) Log.w(TAG, "Consent form: ${formError.message}")
            afterConsent()
        }
    }

    /** Reopens the consent form, for the row in Profile. */
    fun showPrivacyOptions(activity: Activity, onDone: () -> Unit = {}) {
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
            if (formError != null) Log.w(TAG, "Privacy options: ${formError.message}")
            afterConsent()
            onDone()
        }
    }

    private fun afterConsent() {
        val required = consent.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        _state.update { it.copy(privacyOptionsRequired = required) }
        // The same answer decides analytics (docs/ANALYTICS.md), on every
        // path here: first launch, a failed update, and a change from Profile.
        analytics.applyConsent(consent)
        gathered.set(true)
        if (shouldStartAds(adsSwitch.enabled.value, consent.canRequestAds(), consentSettled = true)) {
            startSdk()
        } else {
            // Ads switched off (#214), or consent withdrawn from the privacy
            // options: the banner goes now, not at the next launch.
            _state.update { it.copy(canShowAds = false) }
        }
    }

    private fun startSdk() {
        if (sdkStarted.get()) {
            _state.update { it.copy(canShowAds = true) }
            return
        }
        if (!sdkStarted.compareAndSet(false, true)) return
        // Off the main thread: Google warns that initialising there can cause
        // an ANR. The banner waits for canShowAds, which is set once the SDK
        // reports it is ready, because ads must not be loaded before that.
        scope.launch {
            MobileAds.initialize(
                context,
                InitializationConfig.Builder(BuildConfig.ADMOB_APP_ID).build(),
            ) {
                _state.update { it.copy(canShowAds = consent.canRequestAds()) }
            }
        }
    }

    companion object {
        private const val TAG = "AdsConsent"

        /** The decision, apart from the SDKs, so it can be tested (#214). */
        fun shouldStartAds(enabled: Boolean, canRequestAds: Boolean, consentSettled: Boolean): Boolean =
            enabled && canRequestAds && consentSettled
    }
}
