import FirebaseAnalytics
import FirebaseCore
import Foundation
import SwiftUI

/// Google Analytics for Firebase, behind the consent the ads already ask for
/// (docs/ANALYTICS.md). Named so as not to collide with Firebase's own
/// `Analytics` class.
///
/// Collection starts switched off (FIREBASE_ANALYTICS_COLLECTION_ENABLED in
/// project.yml). Firebase remembers the last `applyConsent()` across launches,
/// so `configure(storedConsent:)` applies the answer UMP stored last time
/// before anything can be logged, and `applyConsent()` runs again once this
/// launch's consent step has settled. A person in the EEA who has not answered
/// is never counted. The ad consent types stay denied for everyone: Analytics
/// here measures the app and is never linked to advertising.
///
/// Every call is a no-op until `configure()` has found a Firebase config, and
/// Debug builds never look for one, so testing never shows up in the numbers.
/// Firebase's calls are thread-safe; this type holds no state of its own
/// beyond whether Firebase started, which is written once at launch.
enum UsageAnalytics {

    /// The things worth counting. Same names as Android's UsageEvent, and no
    /// parameters: which show or which person says more about someone than
    /// "how often is this used" needs.
    enum Event: String {
        case titleAdded = "title_added"
        case episodeWatched = "episode_watched"
        /// "Mark everything up to here", the catch-up action.
        case episodesCaughtUp = "episodes_caught_up"
        case filmWatched = "film_watched"
        case quizCompleted = "quiz_completed"
        case quizPublished = "quiz_published"
        case recommendationSent = "recommendation_sent"
        case userFollowed = "user_followed"
        case tasteSetupStarted = "taste_setup_started"
        case tasteSetupFinished = "taste_setup_finished"
        case tasteSetupSkipped = "taste_setup_skipped"
    }

    nonisolated(unsafe) private static var configured = false

    /// Starts Firebase if this build carries a GoogleService-Info.plist, and
    /// applies the consent UMP stored on a previous launch. Called once, as
    /// the app starts, before anything can log; signed-out launches never
    /// reach the consent step, so this is their only check.
    @MainActor
    static func configure(storedConsent: AnalyticsConsent.Status) {
        #if DEBUG
        return
        #else
        guard !configured,
              Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil
        else { return }
        FirebaseApp.configure()
        configured = true
        CrashReporting.apply()
        applyConsent(storedConsent)
        #endif
    }

    /// Turns collection on or off from the answer UMP stored. Called after
    /// every consent update, a change from Profile's privacy options included,
    /// so a withdrawal stops collection at once.
    ///
    /// - Parameter status: UMP's consent status for this launch.
    static func applyConsent(_ status: AnalyticsConsent.Status) {
        guard configured else { return }
        // Where UMP keeps the IAB TCF answers.
        let defaults = UserDefaults.standard
        let allowed = AnalyticsConsent.allows(
            status: status,
            gdprApplies: defaults.object(forKey: "IABTCF_gdprApplies") as? Int,
            purposeConsents: defaults.string(forKey: "IABTCF_PurposeConsents")
        )
        Analytics.setConsent([
            .analyticsStorage: allowed ? .granted : .denied,
            .adStorage: .denied,
            .adUserData: .denied,
            .adPersonalization: .denied,
        ])
        Analytics.setAnalyticsCollectionEnabled(allowed)
        // Consent to keep an identifier on the device is gone (or was never
        // given), so the one Firebase holds goes too.
        if !allowed { Analytics.resetAnalyticsData() }
    }

    /// A screen_view, under the same names Android reports (ScreenNames.kt).
    static func screen(_ name: String) {
        guard configured else { return }
        Analytics.logEvent(AnalyticsEventScreenView, parameters: [
            AnalyticsParameterScreenName: name,
        ])
    }

    static func log(_ event: Event) {
        guard configured else { return }
        Analytics.logEvent(event.rawValue, parameters: nil)
    }

    /// A share card handed to the target picked in the share sheet (#257). The kind of card is the only
    /// detail: never which title, or whose favourites.
    static func sharedCard(_ kind: ShareCardKind) {
        guard configured else { return }
        Analytics.logEvent("share_card", parameters: ["card_type": kind.rawValue])
    }

    /// Google's standard login event; the method is the only detail.
    static func signedIn(method: String) {
        guard configured else { return }
        Analytics.logEvent(AnalyticsEventLogin, parameters: [AnalyticsParameterMethod: method])
    }

    /// Forgets this install's analytics id on sign-out, so on a shared iPad
    /// the next person's use is not counted as the previous person's.
    static func signedOut() {
        guard configured else { return }
        Analytics.resetAnalyticsData()
    }
}

/// Whether a person's answer to Google's consent form allows analytics. The
/// same rule as Android's AnalyticsConsent, and tested the same way.
///
/// The form is the one the ads already show, so nobody is asked twice.
/// Outside the regions where it is required, UMP says so and analytics runs.
/// Under GDPR it runs only with TCF Purpose 1, "Store and/or access
/// information on a device", which is what Analytics' app-instance id is.
/// Anyone who declined, or whose answer is unknown, is not counted.
enum AnalyticsConsent {

    enum Status: Sendable { case unknown, required, notRequired, obtained }

    static func allows(status: Status, gdprApplies: Int?, purposeConsents: String?) -> Bool {
        switch status {
        case .notRequired:
            return true
        case .obtained:
            // Obtained under a US state law, say: those are about selling and
            // sharing data, which Analytics with ads switched off does neither of.
            return gdprApplies != 1 || purposeConsents?.first == "1"
        case .unknown, .required:
            return false
        }
    }
}

/// The names screens are reported under. The same as Android's, which come
/// from its route patterns (ScreenNames.kt); both apps test against the list
/// in docs/ANALYTICS.md, so a screen renamed on one side fails a test.
enum ScreenName: String, CaseIterable, Sendable {
    case home
    case search
    case library
    case friends
    case profile
    case title
    case quizzes
    case quiz
    case writeQuiz = "quiz/new"
    case friendsUser = "friends/user"
    case friendsPeople = "friends/people"
    case friendsEdit = "friends/edit"
    case friendsRecommendations = "friends/recommendations"
    case history
    case stats
    case server
    case trakt
    case plexAccount = "plex-account"
    case importHistory = "import"
    case notifications
    case myServices = "my-services"
}

extension View {
    /// Reports this screen to Analytics each time it appears, returning to it
    /// from a pushed screen included, the way Android reports a back stack
    /// entry.
    func screenView(_ name: ScreenName) -> some View {
        onAppear { UsageAnalytics.screen(name.rawValue) }
    }
}
