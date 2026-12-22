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
            "friends/likes",
            "friends/likers",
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

/// The custom events, against the list in docs/ANALYTICS.md that Android's
/// UsageEventTest checks too, so the two apps send the same names and
/// parameters.
struct UsageEventTests {

    @Test func namesMatchTheDocumentedList() {
        let documented: Set<String> = [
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
        #expect(UsageAnalytics.Event.names == documented)
    }

    @Test func parametersAreFixedWordsAndBuckets() {
        #expect(UsageAnalytics.Event.titleAdded(.tv).parameters == ["media_type": "tv"])
        #expect(UsageAnalytics.Event.episodeWatched(.upNext).parameters == ["source": "up_next"])
        #expect(UsageAnalytics.Event.watchlistAdded(.movie, source: .friend).parameters
            == ["media_type": "movie", "source": "friend"])
        #expect(UsageAnalytics.Event.titleRated(7).parameters == ["rating": "7"])
        #expect(UsageAnalytics.Event.importFinished(.imdb, items: 12).parameters
            == ["source": "imdb", "item_count": "11-50"])
        #expect(UsageAnalytics.Event.tasteSwipe(.notInterested).parameters == ["verdict": "no"])
        #expect(UsageAnalytics.Event.tipClosed(.episodes, .closed).parameters
            == ["tip": "episodes", "reason": "closed"])
        #expect(UsageAnalytics.Event.searchResultOpened(.tv, position: 1).parameters["position"] == "1")
        #expect(UsageAnalytics.Event.searchResultOpened(.tv, position: 14).parameters["position"] == "10+")
    }

    @Test func everyEventIsOnTheList() {
        let events: [UsageAnalytics.Event] = [
            .titleAdded(.movie), .episodeWatched(.widget), .episodesCaughtUp, .seasonWatched, .filmWatched,
            .episodeUnwatched, .filmUnwatched, .watchlistAdded(.tv, source: .search), .watchlistRemoved(.tv),
            .titleRemoved(.movie), .titleRated(3), .search(results: 2), .searchResultOpened(.movie, position: 2),
            .whereToWatchOpened(.justwatch), .importStarted(.tvTime), .importFinished(.imdb, items: 3),
            .importFailed(.csv), .serviceConnected(.plex), .serviceDisconnected(.trakt),
            .tasteSetupStarted, .tasteSetupFinished, .tasteSetupSkipped, .tasteSwipe(.seen),
            .quizCompleted, .quizPublished, .recommendationSent, .recommendationOpened(.friend), .userFollowed,
            .share(.list), .shareCard(.stats), .notificationOpened(.newEpisode), .settingsChanged(.region),
            .errorShown(.sync), .tipShown(.library), .tipClosed(.episodes, .used),
        ]
        #expect(Set(events.map(\.name)).isSubset(of: UsageAnalytics.Event.names))
    }

    @Test func countsAreBuckets() {
        #expect(UsageAnalytics.Bucket.results(0) == "0")
        #expect(UsageAnalytics.Bucket.results(5) == "1-5")
        #expect(UsageAnalytics.Bucket.results(6) == "6+")
        #expect(UsageAnalytics.Bucket.count(0) == "0")
        #expect(UsageAnalytics.Bucket.count(10) == "1-10")
        #expect(UsageAnalytics.Bucket.count(11) == "11-50")
        #expect(UsageAnalytics.Bucket.count(200) == "51-200")
        #expect(UsageAnalytics.Bucket.count(201) == "200+")
    }

    @Test func mediaServicesByTheirSlugs() {
        #expect(UsageAnalytics.Service(slug: "plex-account") == .plexAccount)
        #expect(UsageAnalytics.Service(slug: "Jellyfin") == .jellyfin)
        #expect(UsageAnalytics.Service(slug: "kodi") == nil)
        #expect(UsageAnalytics.MediaType(raw: "TV_SERIES") == .tv)
        #expect(UsageAnalytics.MediaType(raw: "MOVIE") == .movie)
    }
}
