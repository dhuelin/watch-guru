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

    /// Without the text App Privacy says "no tracking", and asking would end the app (#402).
    @Test func aBuildWithoutTheTrackingTextNeverShowsAds() {
        #expect(!AdsConsent.mayShowAds(switchedOn: true, trackingText: nil))
        #expect(!AdsConsent.mayShowAds(switchedOn: true, trackingText: ""))
        #expect(AdsConsent.mayShowAds(switchedOn: true, trackingText: "Why we ask"))
        #expect(!AdsConsent.mayShowAds(switchedOn: false, trackingText: "Why we ask"))
    }
}
