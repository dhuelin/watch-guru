import Foundation

/// When to ask for an App Store rating (#255): at a happy moment, rarely.
///
/// A happy moment is closing the log sheet after rating an episode 4 stars or
/// more (8 of 10), or with a streak of a week or longer. Even then the app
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

    init(
        defaults: UserDefaults = .standard,
        now: @escaping () -> Date = Date.init,
        version: String = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "" // not copy
    ) {
        self.defaults = defaults
        self.now = now
        self.version = version
    }

    private enum Key {
        static let firstSeen = "reviewPrompt.firstSeen"
        static let logs = "reviewPrompt.logs"
        static let lastAsked = "reviewPrompt.lastAsked"
        static let lastVersion = "reviewPrompt.lastVersion"
    }

    /// Counts one closed log sheet and answers whether to ask now.
    mutating func logClosed(rating: Int?, streak: Int?) -> Bool {
        let today = now()
        if defaults.object(forKey: Key.firstSeen) == nil {
            defaults.set(today, forKey: Key.firstSeen)
        }
        let logs = defaults.integer(forKey: Key.logs) + 1
        defaults.set(logs, forKey: Key.logs)

        let happy = (rating ?? 0) >= Self.happyRating || (streak ?? 0) >= Self.happyStreak
        guard happy, logs >= Self.minimumLogs else { return false }
        guard let firstSeen = defaults.object(forKey: Key.firstSeen) as? Date,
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
