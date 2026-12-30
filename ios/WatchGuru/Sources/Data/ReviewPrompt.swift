import Foundation

/// When to ask for an App Store rating (#255): at a happy moment, rarely.
///
/// A happy moment is closing the log sheet after rating an episode 4 stars or
/// more (8 of 10), or with a streak of a week or longer; rating a film that
/// high; or marking the last episode there is of a series on Up Next, once its
/// Undo has gone (#430). Even then the app
/// only asks when somebody has used it for a while (3 days, 10 logged
/// viewings), not within 120 days of the last ask, and once per version. The
/// system adds its own cap (three times a year) and may show nothing at all;
/// the app never knows, so it never asks twice in a row hoping for a dialog.
///
/// The same rules live in Android's `ReviewPrompt`.
struct ReviewPrompt {

    static let minimumDaysInstalled = 3
    static let minimumLogs = 10
    static let daysBetweenAsks = 120
    static let happyRating = 8
    static let happyStreak = 7

    private let defaults: UserDefaults
    private let now: () -> Date
    private let version: String
    private let widget: WidgetMarkCount

    init(
        defaults: UserDefaults = .standard,
        widget: WidgetMarkCount = WidgetMarkCount(),
        now: @escaping () -> Date = Date.init,
        version: String = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "" // not copy
    ) {
        self.defaults = defaults
        self.widget = widget
        self.now = now
        self.version = version
    }

    private enum Key {
        static let firstSeen = "reviewPrompt.firstSeen"
        static let logs = "reviewPrompt.logs"
        static let lastAsked = "reviewPrompt.lastAsked"
        static let lastVersion = "reviewPrompt.lastVersion"
    }

    /// Counts one viewing the user recorded in the app (`OfflineClient`). The
    /// widget's button runs in a process of its own and keeps its own count
    /// (`WidgetMarkCount`). A season or a catch-up is one action and counts once.
    func record() {
        if defaults.object(forKey: Key.firstSeen) == nil {
            defaults.set(now(), forKey: Key.firstSeen)
        }
        defaults.set(defaults.integer(forKey: Key.logs) + 1, forKey: Key.logs)
    }

    /// Whether the user has recorded a viewing on this phone yet.
    var hasRecorded: Bool { defaults.integer(forKey: Key.logs) > 0 || widget.read() != nil }

    /// Whether to ask now, on Done in the log sheet: a deliberate end of a
    /// task, never in the middle of a binge (Next). Answering yes files the
    /// ask, whether or not the system then shows anything.
    func shouldAsk(rating: Int?, streak: Int?) -> Bool {
        guard (rating ?? 0) >= Self.happyRating || (streak ?? 0) >= Self.happyStreak else { return false }
        return shouldAsk()
    }

    /// The same at a moment that is happy by itself: a series watched to its
    /// end, a film rated high.
    func shouldAsk() -> Bool {
        let today = now()
        let marks = widget.read()
        guard defaults.integer(forKey: Key.logs) + (marks?.count ?? 0) >= Self.minimumLogs else { return false }
        let firstInApp = defaults.object(forKey: Key.firstSeen) as? Date
        guard let firstSeen = [firstInApp, marks?.first].compactMap({ $0 }).min(),
              today.timeIntervalSince(firstSeen) >= Double(Self.minimumDaysInstalled) * 86_400
        else { return false }
        if let lastAsked = defaults.object(forKey: Key.lastAsked) as? Date,
           today.timeIntervalSince(lastAsked) < Double(Self.daysBetweenAsks) * 86_400 {
            return false
        }
        guard defaults.string(forKey: Key.lastVersion) != version else { return false }

        defaults.set(today, forKey: Key.lastAsked)
        defaults.set(version, forKey: Key.lastVersion)
        return true
    }
}
