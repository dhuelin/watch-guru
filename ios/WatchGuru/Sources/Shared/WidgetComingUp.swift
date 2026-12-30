import Foundation

/// What the Coming up widget draws, written by the app (#281).
///
/// The same arrangement as ``WidgetFeed``: the app fetches, the widget reads a
/// file in the App Group and never makes a request of its own. Its own file
/// rather than a second list in the Up Next feed, because the two are written
/// at different moments and a write of one must not race the other away.
struct ComingUpFeed: Codable, Equatable, Sendable {

    /// One series' episodes airing on one day, as one row: a season dropped at
    /// once is one release, as on the app's calendar.
    struct Release: Codable, Equatable, Sendable, Identifiable {
        var id: String { "\(titleId)|\(day)" }

        let titleId: Int64
        let title: String
        /// `S02E05 · Name`, or `S02E01–E08 · 8 episodes`. Built by the app
        /// (`ComingUpEntry.episodeLine`), so both read the same.
        let episodeLine: String
        /// The local calendar day it airs, `yyyy-MM-dd`. A string rather than a
        /// `Date`: a day has no instant, and a `Date` written in one zone reads
        /// as the day before in another.
        let day: String
        /// Where it streams, when the server already knows.
        let serviceName: String?
        /// "New season", "Season finale" and the like, as the app's calendar
        /// badges them (`KindBadge`); nil for a plain episode.
        let badge: String?
        /// The poster, in the artwork folder, when it has been downloaded.
        let artwork: String?
    }

    /// In day order.
    let releases: [Release]
    let storedAt: Date

    /// Releases on or after the day that holds `date`.
    ///
    /// The widget asks this once per timeline entry, one entry per midnight,
    /// so yesterday's episode leaves and "Tomorrow" becomes "Today" without
    /// the app being opened.
    func upcoming(from date: Date, calendar: Calendar = .current) -> [Release] {
        let today = calendar.startOfDay(for: date)
        return releases.filter { release in
            guard let day = Self.date(of: release.day, calendar: calendar) else { return false }
            return day >= today
        }
    }

    /// `yyyy-MM-dd` for a local day, Gregorian whatever the phone counts in.
    static func dayString(_ date: Date, calendar: Calendar = .current) -> String {
        let parts = calendar.gregorian.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0) // not copy
    }

    /// The start of a `yyyy-MM-dd` day in `calendar`'s zone.
    static func date(of day: String, calendar: Calendar = .current) -> Date? {
        let parts = day.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.gregorian.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }
}

/// Reading and writing the Coming up feed.
struct ComingUpFeedStore: Sendable {

    private static let fileName = "widget-coming-up.json"

    private let directory: URL

    init(directory: URL = WidgetSharing.offlineDirectory) {
        self.directory = directory
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    private var url: URL { directory.appending(path: Self.fileName) }

    func read() -> ComingUpFeed? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(ComingUpFeed.self, from: data)
    }

    func write(_ feed: ComingUpFeed) {
        guard let data = try? JSONEncoder().encode(feed) else { return }
        try? data.write(to: url, options: .atomic)
    }

    func clear() {
        try? FileManager.default.removeItem(at: url)
    }
}
