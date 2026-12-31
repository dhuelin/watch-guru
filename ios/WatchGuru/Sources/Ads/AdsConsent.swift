import AppTrackingTransparency
@preconcurrency import GoogleMobileAds
import SwiftUI
@preconcurrency import UserMessagingPlatform

/// Google's consent flow (UMP), Apple's tracking prompt and the start of the
/// Mobile Ads SDK, once per launch.
///
/// The order is Google's: consent first, then App Tracking Transparency, then
/// the SDK. The SDK may preload as it starts, and in a consent region (EEA, UK,
/// Switzerland) nothing may be requested before the user has answered.
///
/// Nothing of the ads part runs until the backend switches ads on (#214):
/// no SDK, no tracking prompt, no request. The consent form still does,
/// because analytics reads its answer. The same goes for a build without the
/// text of Apple's prompt (#402): it stays without ads whatever the switch says.
///
/// Every failure ends in "no ads this launch" rather than a retry: an ad
/// blocker, no network and a misconfigured AdMob message all look the same
/// from here, and none of them is the user's problem.
@Observable
@MainActor
final class AdsConsent {

    /// False until consent has been settled for this launch, it allows ads,
    /// and the SDK has started. The banner reserves no space before then.
    private(set) var canShowAds = false

    /// Whether the user must be able to change their consent later -- UMP's
    /// call, true in consent regions. Profile shows its row only then.
    private(set) var privacyOptionsRequired = false

    /// The backend's switch (#214), from ``AppUpdate/adsEnabled``, in a build
    /// that may ask the tracking question.
    @ObservationIgnored private var enabled = false
    /// True once this launch's consent form has been dealt with. Only then
    /// may a switch-on go to the tracking prompt: before, the prompt would
    /// land on top of the form.
    @ObservationIgnored private var consentSettled = false
    /// The tracking prompt or SDK start in progress, so two paths (gather and
    /// a switch-on) never ask twice.
    @ObservationIgnored private var settling: Task<Void, Never>?
    @ObservationIgnored private var gathered = false
    @ObservationIgnored private var sdkStarted = false
    @ObservationIgnored private var prepared = false

    /// Reads this launch's consent status from UMP without showing anything,
    /// and applies it to analytics.
    ///
    /// Separate from `gather()` so a new account's taste setup, which comes
    /// before any prompt (#232), is still counted where consent is not
    /// required: on a first install the stored status is unknown, and
    /// analytics stays off until something applies a real answer.
    func prepare() async {
        guard !prepared else { return }
        prepared = true

        let parameters = RequestParameters()
        #if DEBUG
        // Asked as if in the EEA, so the form can be seen from anywhere.
        // Simulators are test devices by default; a phone needs its hashed id
        // added here, which the SDK prints to the console.
        let debug = DebugSettings()
        debug.geography = .EEA
        parameters.debugSettings = debug
        #endif

        // A returning user who answered last time can have ads while this
        // launch's update is in flight.
        if enabled, ConsentInformation.shared.canRequestAds { startSDK() }

        do {
            try await ConsentInformation.shared.requestConsentInfoUpdate(with: parameters)
        } catch {
            // Last launch's answer still counts: canRequestAds reads it from
            // storage.
            print("Ad consent: \(error.localizedDescription)")
        }
        UsageAnalytics.applyConsent(Self.analyticsStatus(ConsentInformation.shared.consentStatus))
    }

    /// Shows UMP's form if the user has to answer, then Apple's tracking
    /// prompt if it has never been shown. Only the first call in a launch
    /// does anything.
    func gather() async {
        guard !gathered else { return }
        gathered = true

        await prepare()
        do {
            try await ConsentForm.loadAndPresentIfRequired(from: nil)
        } catch {
            print("Ad consent: \(error.localizedDescription)")
        }
        consentSettled = true
        await settle()
    }

    /// Follows the backend's switch (#214). Off hides the banner at once;
    /// on, once consent has been asked this launch, goes on to the
    /// tracking prompt and the SDK, so it needs no new launch either.
    func setEnabled(_ switchedOn: Bool) async {
        let on = Self.mayShowAds(switchedOn: switchedOn, trackingText: Self.trackingText)
        guard on != enabled else { return }
        enabled = on
        if !on {
            canShowAds = false
        } else if consentSettled {
            await settle()
        }
    }

    /// Reopens the consent form, for the row in Profile.
    func showPrivacyOptions() async {
        do {
            try await ConsentForm.presentPrivacyOptionsForm(from: nil)
        } catch {
            print("Ad privacy options: \(error.localizedDescription)")
        }
        consentSettled = true
        await settle()
    }

    /// One at a time: a second caller waits for the first and asks nothing.
    private func settle() async {
        if let settling {
            await settling.value
            return
        }
        let task = Task { await settleNow() }
        settling = task
        await task.value
        settling = nil
    }

    /// The text of Apple's tracking prompt in this build's Info.plist.
    nonisolated static var trackingText: String? {
        Bundle.main.object(forInfoDictionaryKey: "NSUserTrackingUsageDescription") as? String // not copy
    }

    /// A build without the text was submitted with "no tracking" in App
    /// Privacy, and iOS ends an app that asks without it (docs/ADS.md).
    nonisolated static func mayShowAds(switchedOn: Bool, trackingText: String?) -> Bool {
        switchedOn && trackingText?.isEmpty == false
    }

    /// The decision, apart from the SDKs, so it can be tested.
    nonisolated static func shouldStartAds(enabled: Bool, canRequestAds: Bool, consentSettled: Bool) -> Bool {
        enabled && canRequestAds && consentSettled
    }

    private func settleNow() async {
        privacyOptionsRequired =
            ConsentInformation.shared.privacyOptionsRequirementStatus == .required
        // The same answer decides analytics (docs/ANALYTICS.md), on every
        // path here: first launch, a failed update, and a change from Profile.
        UsageAnalytics.applyConsent(Self.analyticsStatus(ConsentInformation.shared.consentStatus))
        guard Self.shouldStartAds(enabled: enabled, canRequestAds: ConsentInformation.shared.canRequestAds,
                                  consentSettled: consentSettled) else {
            // Ads switched off (#214), or consent withdrawn from the privacy
            // options: the banner goes now, not at the next launch.
            canShowAds = false
            return
        }
        // Only when it has never been answered. If AdMob's IDFA explainer
        // message is set up, UMP has already shown the prompt with it; this
        // covers the case where it is not, because declaring tracking without
        // ever asking is what App Review rejects. Apple ignores the request
        // unless the app is active, which it is: this runs from a view task.
        if ATTrackingManager.trackingAuthorizationStatus == .notDetermined {
            _ = await ATTrackingManager.requestTrackingAuthorization()
        }
        startSDK()
    }

    private func startSDK() {
        guard !sdkStarted else {
            self.canShowAds = enabled && ConsentInformation.shared.canRequestAds
            return
        }
        sdkStarted = true
        // The async form: a completion closure written here would be
        // main-actor isolated under Swift 6 and trap if the SDK called it
        // from another thread.
        Task {
            _ = await MobileAds.shared.start()
            // Switched off while it started: no banner after all.
            self.canShowAds = self.enabled && ConsentInformation.shared.canRequestAds
        }
    }

    /// The consent status UMP stored on a previous launch, for analytics to
    /// start from before this launch's update (docs/ANALYTICS.md).
    static func storedAnalyticsStatus() -> AnalyticsConsent.Status {
        analyticsStatus(ConsentInformation.shared.consentStatus)
    }

    private static func analyticsStatus(_ status: ConsentStatus) -> AnalyticsConsent.Status {
        switch status {
        case .notRequired: .notRequired
        case .obtained: .obtained
        case .required: .required
        default: .unknown
        }
    }
}
