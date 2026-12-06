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

/// The screen names, against the list in docs/ANALYTICS.md that Android's
/// ScreenNamesTest checks too, so the two apps report the same names.
struct ScreenNameTests {

    @Test func namesMatchTheDocumentedList() {
        let documented: Set<String> = [
            "home",
            "search",
            "library",
            "friends",
            "profile",
            "title",
            "quizzes",
            "quiz",
            "quiz/new",
            "friends/user",
            "friends/people",
            "friends/edit",
            "friends/recommendations",
            "history",
            "stats",
            "server",
            "trakt", "plex-account",
            "import",
            "notifications",
            "my-services",
        ]
        #expect(Set(ScreenName.allCases.map(\.rawValue)) == documented)
    }
}
