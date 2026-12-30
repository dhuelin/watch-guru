import FirebaseAnalytics
import FirebaseCore
import Foundation
import SwiftUI
import WatchGuruAPI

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

    /// The things worth counting, under the same names and parameters as
    /// Android's UsageEvent (docs/ANALYTICS.md). A parameter is only ever a
    /// fixed word, a count bucket or a rating: never a title, an id, a search
    /// term or a handle, which say more about someone than "how often is
    /// this used" needs.
    struct Event: Equatable, Sendable {
        let name: String
        let parameters: [String: String]

        /// Private, so a parameter can only come from the factories below:
        /// fixed words, buckets and a rating, never free text.
        fileprivate init(_ name: String, _ parameters: [String: String] = [:]) {
            self.name = name
            self.parameters = parameters
        }

        static let episodesCaughtUp = Event("episodes_caught_up")
        static let seasonWatched = Event("season_watched")
        static let filmWatched = Event("film_watched")
        static let episodeUnwatched = Event("episode_unwatched")
        static let filmUnwatched = Event("film_unwatched")
        static let quizCompleted = Event("quiz_completed")
        static let quizPublished = Event("quiz_published")
        static let recommendationSent = Event("recommendation_sent")
        static let userFollowed = Event("user_followed")
        static let tasteSetupStarted = Event("taste_setup_started")
        static let tasteSetupFinished = Event("taste_setup_finished")
        static let tasteSetupSkipped = Event("taste_setup_skipped")

        static func titleAdded(_ type: MediaType) -> Event {
            Event("title_added", ["media_type": type.rawValue])
        }

        static func episodeWatched(_ source: EpisodeSource) -> Event {
            Event("episode_watched", ["source": source.rawValue])
        }

        static func watchlistAdded(_ type: MediaType, source: AddSource) -> Event {
            Event("watchlist_added", ["media_type": type.rawValue, "source": source.rawValue])
        }

        static func watchlistRemoved(_ type: MediaType) -> Event {
            Event("watchlist_removed", ["media_type": type.rawValue])
        }

        static func titleRemoved(_ type: MediaType) -> Event {
            Event("title_removed", ["media_type": type.rawValue])
        }

        /// A rating set, on the ten-point scale the stars hold (1 to 10).
        static func titleRated(_ rating: Double) -> Event {
            Event("title_rated", ["rating": String(Int(rating.rounded()))])
        }

        /// Google's standard search event, without its search_term.
        static func search(results: Int) -> Event {
            Event("search", ["results": Bucket.results(results)])
        }

        /// - Parameter position: 1 for the first result.
        static func searchResultOpened(_ type: MediaType, position: Int) -> Event {
            Event("search_result_opened", [
                "media_type": type.rawValue,
                "position": position >= 10 ? "10+" : String(max(position, 1)),
            ])
        }

        static func whereToWatchOpened(_ provider: Provider) -> Event {
            Event("where_to_watch_opened", ["provider": provider.rawValue])
        }

        static func importStarted(_ source: ImportSource) -> Event {
            Event("import_started", ["source": source.rawValue])
        }

        /// `item_count`, not Google's reserved `items` (an e-commerce array).
        static func importFinished(_ source: ImportSource, items: Int) -> Event {
            Event("import_finished", ["source": source.rawValue, "item_count": Bucket.count(items)])
        }

        static func importFailed(_ source: ImportSource) -> Event {
            Event("import_failed", ["source": source.rawValue])
        }

        static func serviceConnected(_ service: Service) -> Event {
            Event("service_connected", ["service": service.rawValue])
        }

        static func serviceDisconnected(_ service: Service) -> Event {
            Event("service_disconnected", ["service": service.rawValue])
        }

        /// A sync the person started. `added` is a bucket of what it brought
        /// in, or "background" when the server carries on without waiting.
        static func syncRun(_ service: Service, kind: SyncKind, result: SyncResultResponse) -> Event {
            let added = result.running == true ? "background" : Bucket.count(result.imported)
            return Event("sync_run", ["service": service.rawValue, "kind": kind.rawValue, "added": added])
        }

        static func tasteSwipe(_ verdict: TasteSwipe.Verdict) -> Event {
            let word = switch verdict {
            case .seen: "seen"
            case .want: "want"
            case .notInterested: "no"
            case .skip: "skip"
            case .unknownDefaultOpenApi: "other"
            }
            return Event("taste_swipe", ["verdict": word])
        }

        static func recommendationOpened(_ source: RecommendationSource) -> Event {
            Event("recommendation_opened", ["source": source.rawValue])
        }

        /// Google's standard share event, without an item id.
        static func share(_ content: ShareContent) -> Event {
            Event("share", ["content_type": content.rawValue])
        }

        static func notificationOpened(_ kind: NotificationKind) -> Event {
            Event("notification_opened", ["type": kind.rawValue])
        }

        static func settingsChanged(_ setting: Setting) -> Event {
            Event("settings_changed", ["setting": setting.rawValue])
        }

        static func errorShown(_ area: ErrorArea) -> Event {
            Event("error_shown", ["area": area.rawValue])
        }

        static func shareCard(_ kind: ShareCardKind) -> Event {
            Event("share_card", ["card_type": kind.rawValue])
        }

        /// A one-time tip on screen for the first time (#336).
        static func tipShown(_ tip: TipName) -> Event {
            Event("tip_shown", ["tip": tip.rawValue])
        }

        /// A tip that had been shown, gone for good.
        static func tipClosed(_ tip: TipName, _ outcome: TipOutcome) -> Event {
            Event("tip_closed", ["tip": tip.rawValue, "reason": outcome.rawValue])
        }

        /// Every event name the app sends, for the test that holds both apps
        /// to the list in docs/ANALYTICS.md. Firebase's own `screen_view`,
        /// `login` and `sign_up` are sent beside these.
        static let names: Set<String> = [
            "title_added", "episode_watched", "episodes_caught_up", "season_watched", "film_watched",
            "episode_unwatched", "film_unwatched", "watchlist_added", "watchlist_removed", "title_removed",
            "title_rated", "search", "search_result_opened", "where_to_watch_opened",
            "import_started", "import_finished", "import_failed",
            "service_connected", "service_disconnected", "sync_run",
            "taste_setup_started", "taste_setup_finished", "taste_setup_skipped", "taste_swipe",
            "quiz_completed", "quiz_published", "recommendation_sent", "recommendation_opened",
            "user_followed", "share", "share_card", "notification_opened", "settings_changed", "error_shown",
            "tip_shown", "tip_closed",
        ]
    }

    enum MediaType: String, Sendable {
        case tv, movie

        /// From any of the generated clients' title types, which all share
        /// these raw values.
        init(raw: String) { self = raw == "TV_SERIES" ? .tv : .movie }
    }

    enum EpisodeSource: String, Sendable {
        case upNext = "up_next", details, swipe, widget
    }

    enum AddSource: String, Sendable {
        case search, details, library, recommendation, friend
    }

    enum ImportSource: String, Sendable {
        case tvTime = "tv_time", todoMovies = "todo_movies", letterboxd, imdb, netflix, csv

        init(_ source: ImportPreviewResponse.Source) {
            self = switch source {
            case .tvTime: .tvTime
            case .todoMovies: .todoMovies
            case .letterboxd: .letterboxd
            case .imdb: .imdb
            case .netflix: .netflix
            case .watchGuru, .unknown, .unknownDefaultOpenApi: .csv
            }
        }
    }

    enum Service: String, Sendable {
        case plex, plexAccount = "plex_account", jellyfin, emby, trakt

        /// A media server's slug as the API names it, if it is one of ours.
        init?(slug: String) {
            switch slug.lowercased() {
            case "plex": self = .plex
            case "plex-account": self = .plexAccount
            case "jellyfin": self = .jellyfin
            case "emby": self = .emby
            case "trakt": self = .trakt
            default: return nil
            }
        }
    }

    /// "Sync now", or the whole history again. Scheduled syncs run on the
    /// server and are not counted here.
    enum SyncKind: String, Sendable { case now, full }

    /// TMDB gives one JustWatch page per title, not a link per service.
    enum Provider: String, Sendable { case justwatch }

    /// The only kind the server sends today is a new episode.
    enum NotificationKind: String, Sendable {
        case newEpisode = "new_episode", other
    }

    /// `app` is kept for suggestions the app makes itself; none yet.
    enum RecommendationSource: String, Sendable { case friend, app }

    enum ShareContent: String, Sendable { case title, profile, list, invite }

    /// The app language is the system's setting, so it is a user property.
    enum Setting: String, Sendable {
        case region, streamingServices = "streaming_services", notifications
    }

    /// The one-time tips for hidden gestures (#336).
    enum TipName: String, Sendable { case episodes, library }

    /// How a tip went away: closed by the person, or its gesture was used.
    enum TipOutcome: String, Sendable { case closed, used }

    enum ErrorArea: String, Sendable { case signIn = "sign_in", sync, `import`, network }

    /// Counts as buckets, so a report shows a shape and never a person's
    /// exact number.
    enum Bucket {
        static func results(_ n: Int) -> String {
            switch n {
            case ...0: "0"
            case 1...5: "1-5"
            default: "6+"
            }
        }

        /// Items, titles, friends: 0, 1–10, 11–50, 51–200, 200+.
        static func count(_ n: Int) -> String {
            switch n {
            case ...0: "0"
            case 1...10: "1-10"
            case 11...50: "11-50"
            case 51...200: "51-200"
            default: "200+"
            }
        }
    }

    nonisolated(unsafe) private static var configured = false
    /// What the last `applyConsent` decided. Written and read on the main
    /// actor only, like `waiting`.
    nonisolated(unsafe) private static var allowed = false

    /// Whether that was a person's answer, or the word that none is needed.
    @MainActor private static var answered = false

    /// Whether usage statistics are being collected right now, for the
    /// Diagnostics screen (#323).
    @MainActor
    static var isCollecting: Bool { allowed }
    /// Events from before this launch's consent step has answered, sent once
    /// it allows them and dropped if it does not (`logOnceConsented`).
    nonisolated(unsafe) private static var waiting: [Event] = []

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
        set(.appLanguage, ContentLanguage.current())
        #endif
    }

    /// Turns collection on or off from the answer UMP stored. Called after
    /// every consent update, a change from Profile's privacy options included,
    /// so a withdrawal stops collection at once.
    ///
    /// - Parameter status: UMP's consent status for this launch.
    @MainActor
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
        Self.allowed = allowed
        answered = status != .required && status != .unknown
        // Consent to keep an identifier on the device is gone (or was never
        // given), so the one Firebase holds goes too. A reset clears the user
        // properties as well, so the ones known so far are set again; with
        // collection on, that is what sends them.
        if !allowed { Analytics.resetAnalyticsData() }
        setPropertiesAgain()
        // A real answer, either way, settles what was waiting for one.
        // "Required" is not one yet: the form is about to ask.
        guard !waiting.isEmpty else { return }
        if !allowed, !answered { return }
        let settled = waiting
        waiting = []
        if allowed { settled.forEach(log) }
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
        Analytics.logEvent(event.name, parameters: event.parameters.isEmpty ? nil : event.parameters)
    }

    /// Logs now if consent already allows it, or holds the event until this
    /// launch's consent step answers. For a sign-in: on a fresh install the
    /// consent step only runs after it, so logged at once it would land while
    /// collection is still off and never be counted. After a no it is dropped,
    /// not kept for a change of mind later in the same launch.
    @MainActor
    static func logOnceConsented(_ event: Event) {
        guard configured else { return }
        if allowed { log(event) } else if !answered { waiting.append(event) }
    }

    /// Google's standard `sign_up` for the sign-in that created the account,
    /// else its standard `login`; the method is the only detail.
    @MainActor
    static func signedIn(method: SignInMethod, newAccount: Bool) {
        logOnceConsented(Event(
            newAccount ? AnalyticsEventSignUp : AnalyticsEventLogin,
            [AnalyticsParameterMethod: method.rawValue]
        ))
    }

    enum SignInMethod: String, Sendable { case google, apple, email }

    /// The user properties (docs/ANALYTICS.md), each a bucket or a fixed
    /// word. Set whenever the app learns them; Firebase keeps the last value
    /// and sends it with every later event.
    enum Property: String {
        case librarySize = "library_size"
        case connectedServices = "connected_services"
        case onboarded
        case friends
        case appLanguage = "app_language"
    }

    /// The last value of each property, set again after a reset (which
    /// clears them in Firebase) and once consent allows collection, so a
    /// value learnt before either is not lost. Behind `propertiesLock`: the
    /// client actor sets them while the main actor applies consent.
    nonisolated(unsafe) private static var properties: [Property: String] = [:]
    private static let propertiesLock = NSLock()

    static func set(_ property: Property, _ value: String) {
        guard configured else { return }
        propertiesLock.withLock { properties[property] = value }
        Analytics.setUserProperty(value, forName: property.rawValue)
    }

    private static func setPropertiesAgain() {
        for (property, value) in propertiesLock.withLock({ properties }) {
            Analytics.setUserProperty(value, forName: property.rawValue)
        }
    }

    /// `library_size` from the number of titles in the library.
    static func setLibrarySize(_ count: Int) {
        set(.librarySize, Bucket.count(count))
    }

    /// Where the services last seen connected are kept, so that one
    /// screen's answer about Trakt does not overwrite what Plex said earlier.
    private static let connectionsKey = "analytics.connectedServices"

    /// Records what the app just learnt about one service and sets
    /// `connected_services` from everything known: none, the one service, or
    /// "several".
    static func noteConnection(_ service: Service, connected: Bool) {
        guard configured else { return }
        let defaults = UserDefaults.standard
        var known = Set(defaults.stringArray(forKey: connectionsKey) ?? [])
        if connected { known.insert(service.rawValue) } else { known.remove(service.rawValue) }
        defaults.set(known.sorted(), forKey: connectionsKey)
        let value: String = switch known.count {
        case 0: "none"
        case 1: known.first!
        default: "several"
        }
        set(.connectedServices, value)
    }

    /// Forgets this install's analytics id on sign-out, so on a shared iPad
    /// the next person's use is not counted as the previous person's.
    @MainActor
    static func signedOut() {
        guard configured else { return }
        // The next person's answer does not speak for the last one.
        waiting = []
        UserDefaults.standard.removeObject(forKey: connectionsKey)
        Analytics.resetAnalyticsData()
        // The next person's library, services and friends are theirs to
        // report; the language on this phone stays.
        propertiesLock.withLock { properties = properties.filter { $0.key == .appLanguage } }
        setPropertiesAgain()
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
    case friendsLikes = "friends/likes"
    case friendsLikers = "friends/likers"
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
