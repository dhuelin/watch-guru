import Testing
@testable import WatchGuru

/// Ads start only when switched on, allowed by consent, and after the form (#214).
struct AdsSwitchTests {

    @Test func startsOnlyWhenAllThreeHold() {
        #expect(AdsConsent.shouldStartAds(enabled: true, canRequestAds: true, consentSettled: true))
        #expect(!AdsConsent.shouldStartAds(enabled: false, canRequestAds: true, consentSettled: true))
        #expect(!AdsConsent.shouldStartAds(enabled: true, canRequestAds: false, consentSettled: true))
        // Switched on mid-launch while the consent form is still up: wait for it.
        #expect(!AdsConsent.shouldStartAds(enabled: true, canRequestAds: true, consentSettled: false))
    }
}
