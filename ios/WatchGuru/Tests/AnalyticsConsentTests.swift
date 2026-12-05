import Testing
@testable import WatchGuru

/// Who is counted, from Google's consent answer. Same cases as Android's
/// AnalyticsConsentTest, so the two apps cannot drift apart.
struct AnalyticsConsentTests {

    @Test func outsideTheConsentRegionsAnalyticsRuns() {
        #expect(AnalyticsConsent.allows(status: .notRequired, gdprApplies: nil, purposeConsents: nil))
    }

    @Test func underGDPRItRunsOnlyWithPurposeOne() {
        #expect(AnalyticsConsent.allows(status: .obtained, gdprApplies: 1, purposeConsents: "1111111111"))
        #expect(AnalyticsConsent.allows(status: .obtained, gdprApplies: 1, purposeConsents: "1000000000"))
        #expect(!AnalyticsConsent.allows(status: .obtained, gdprApplies: 1, purposeConsents: "0111111111"))
        #expect(!AnalyticsConsent.allows(status: .obtained, gdprApplies: 1, purposeConsents: ""))
        #expect(!AnalyticsConsent.allows(status: .obtained, gdprApplies: 1, purposeConsents: nil))
    }

    @Test func anAnswerUnderAnotherLawNeedsNoTCFPurposes() {
        #expect(AnalyticsConsent.allows(status: .obtained, gdprApplies: 0, purposeConsents: nil))
        #expect(AnalyticsConsent.allows(status: .obtained, gdprApplies: nil, purposeConsents: nil))
    }

    @Test func noAnswerYetIsNotConsent() {
        #expect(!AnalyticsConsent.allows(status: .required, gdprApplies: 1, purposeConsents: "1111"))
        #expect(!AnalyticsConsent.allows(status: .unknown, gdprApplies: nil, purposeConsents: nil))
    }
}
