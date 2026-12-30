import Foundation

/// What the app and its widget both know.
///
/// A widget on iOS is a separate process in a separate bundle, so nothing is
/// shared by default — not a file, not a Keychain item, not a constant. This
/// file is compiled into both targets and is the only place that says where the
/// shared things are.
///
/// It is deliberately thin. The widget does **not** link the app's networking,
/// the generated API client, or the sync engine: a widget extension has a hard
/// memory budget (tens of megabytes, and it is killed rather than warned), and
/// linking an app into one to reuse four fields is how widgets end up as blank
/// rectangles on somebody's home screen.
enum WidgetSharing {

    /// The App Group both targets are entitled to.
    ///
    /// Must match `com.apple.security.application-groups` in *both*
    /// targets' `entitlements:` blocks in project.yml. A mismatch is not a build error: the container
    /// lookup simply returns nil and the widget quietly has no data.
    static let appGroup = "group.dev.huelin.watchguru"

    /// Where the offline files live, shared by both processes.
    ///
    /// Falls back to the process's own caches directory when the group is not
    /// available — which happens in unit tests and previews, where there is no
    /// entitlement. The fallback is per-process and therefore unshared, which
    /// is correct for a test and useless for a widget; the widget treats an
    /// empty feed as "nothing to show" rather than as an error, so the failure
    /// mode is a quiet widget rather than a crashing one.
    static var offlineDirectory: URL { sharedDirectory.appending(path: "offline") }

    /// What both processes can read, with the fallback described above.
    static var sharedDirectory: URL {
        FileManager.default
            .containerURL(forSecurityApplicationGroupIdentifier: appGroup)
            ?? URL.cachesDirectory
    }

    /// The API, for both the app and the widget's one request.
    ///
    /// One definition rather than two: a widget pointed at a different host
    /// than the app is a bug that looks like an authentication problem.
    ///
    /// The simulator reaches a backend on the developer's machine at
    /// `localhost`; a device does not, which is the usual first surprise.
    ///
    /// A release build reads `WatchGuruAPIBaseURL` from its own Info.plist,
    /// which the `WATCH_GURU_API_BASE_URL` build setting fills in for both the
    /// app and the widget. The literal below is only the fallback for a plist
    /// that somehow lacks it.
    static var defaultBaseURL: URL {
        #if DEBUG
        URL(string: "http://localhost:8080")!
        #else
        (Bundle.main.object(forInfoDictionaryKey: "WatchGuruAPIBaseURL") as? String)
            .flatMap { $0.isEmpty ? nil : URL(string: $0) }
            ?? URL(string: "https://watch-guru-api.fly.dev")!
        #endif
    }
}

/// What the widget draws, written by the app.
///
/// A purpose-built file rather than the app's own Up Next cache, whose envelope
/// is generic over the generated `UpNextResponse` — decoding that in the widget
/// would mean linking the whole generated package for six fields. This shape is
/// the widget's contract with the app, and it changes only when the widget
/// needs something new.
struct WidgetFeed: Codable, Equatable, Sendable {

    /// One series and the episode it is waiting on.
    struct Episode: Codable, Equatable, Sendable, Identifiable {
        var id: Int64 { episodeId }

        let titleId: Int64
        let episodeId: Int64
        let title: String
        let episodeCode: String
        let episodeName: String?
        let watchedEpisodes: Int
        let airedEpisodes: Int
        /// The series poster and the episode still in the artwork folder
        /// (``WidgetArtwork``), once downloaded. Optional so a feed written
        /// before #281 still reads.
        var poster: String? = nil
        var still: String? = nil
        /// What comes after this episode once it has been watched, a few at
        /// most, as the server said it (#440). Optional so an older feed still
        /// reads, and an older server.
        var following: [Following]? = nil

        /// An episode further along in the same series.
        struct Following: Codable, Equatable, Sendable {
            let episodeId: Int64
            let code: String
            let name: String?
        }

        /// The row once its episode has been watched, or nil when nothing is
        /// known to follow. Without a still: that was of this episode, and the
        /// poster stands in for it.
        var watched: Episode? {
            guard let next = following?.first else { return nil }
            return Episode(
                titleId: titleId,
                episodeId: next.episodeId,
                title: title,
                episodeCode: next.code,
                episodeName: next.name,
                watchedEpisodes: min(watchedEpisodes + 1, airedEpisodes),
                airedEpisodes: airedEpisodes,
                poster: poster,
                following: following.map { Array($0.dropFirst()) }
            )
        }

        /// Watched share of the aired episodes, 0 to 1.
        var progress: Double {
            airedEpisodes > 0 ? min(1, Double(watchedEpisodes) / Double(airedEpisodes)) : 0
        }

        /// `S2E4 · Woe's Hollow`, or just the code when the name is unknown.
        ///
        /// The episode's localised place (#347), a separator and a title the
        /// server supplied: no sentence to translate, so a plain `String`.
        /// Here rather than in the view so the app, the widget and the tests
        /// all render a row the same way.
        var subtitle: String {
            let place = EpisodePlace.short(episodeCode)
            return episodeName.map { "\(place) · \($0)" } ?? place
        }

        /// The subtitle as VoiceOver says it: the place in full (#381).
        var spokenSubtitle: String {
            let place = EpisodePlace.spoken(episodeCode)
            return episodeName.map { "\(place) · \($0)" } ?? place
        }
    }

    let entries: [Episode]

    /// When the app last wrote this.
    ///
    /// The widget shows it when the feed is old, because a home screen gives no
    /// other clue that what it is looking at is from Tuesday.
    let storedAt: Date
}

/// Reading and writing the feed.
///
/// Its own file rather than a key in the snapshot cache: the cache is read
/// through by screens that can fall back to the network, and this one is read by
/// a process that cannot. Keeping them apart means a change to caching policy
/// cannot silently empty the home screen.
struct WidgetFeedStore: Sendable {

    private static let fileName = "widget-feed.json"

    private let directory: URL

    init(directory: URL = WidgetSharing.offlineDirectory) {
        self.directory = directory
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    private var url: URL { directory.appending(path: Self.fileName) }

    func read() -> WidgetFeed? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(WidgetFeed.self, from: data)
    }

    /// - Note: `.atomic`, so a process killed mid-write leaves the previous feed
    ///   rather than a truncated one the widget would discard.
    func write(_ feed: WidgetFeed) {
        guard let data = try? JSONEncoder().encode(feed) else { return }
        try? data.write(to: url, options: .atomic)
    }

    /// Called on sign-out. The feed is the user's viewing, in all but name.
    func clear() {
        try? FileManager.default.removeItem(at: url)
    }
}

extension WidgetFeedStore {

    /// Moves one series past an episode, leaving the rest.
    ///
    /// Both the app and the widget need this and for the same reason: a mark has
    /// been accepted, and the home screen must stop offering that episode before
    /// anything refetches Up Next. Neither side works out what the *next*
    /// episode of that series is: the server said so with the list, a few
    /// episodes ahead (#440). Past those the row goes and the one below moves
    /// up, until the app has a new list. An episode marked further along, on
    /// the title screen say, is left out of what the row goes on to.
    ///
    /// `storedAt` is deliberately unchanged: the feed is no fresher than it was,
    /// and claiming otherwise would suppress the "as of" note that tells the
    /// user how old this is.
    func advance(past episodeId: Int64) {
        guard let current = read() else { return }
        write(
            WidgetFeed(
                entries: current.entries.compactMap { row in
                    var row = row
                    row.following?.removeAll { $0.episodeId == episodeId }
                    return row.episodeId == episodeId ? row.watched : row
                },
                storedAt: current.storedAt
            )
        )
    }

    /// Drops a series from the feed, whatever episode its row offers.
    ///
    /// For a mark that covers a range, "everything up to here" or a whole
    /// season (#412): the row's episode is nearly always one of those just
    /// marked, and a tap on it would be a second viewing. `storedAt` stays,
    /// for the same reason as in ``advance(past:)``.
    func remove(titleId: Int64) {
        guard let current = read() else { return }
        write(
            WidgetFeed(
                entries: current.entries.filter { $0.titleId != titleId },
                storedAt: current.storedAt
            )
        )
    }
}

/// How many episodes were marked from the home screen, and since when (#576).
///
/// For the app's `ReviewPrompt`, which counts what is recorded in the app
/// itself. Only the widget counts in it, so the two processes never write over
/// each other; the app removes it at most (Diagnostics). It says how much this
/// phone was used, not what was watched, so like the app's own count it
/// outlives a sign-out. A file rather than shared `UserDefaults`, which would need a
/// reason of its own in a privacy manifest for each of them.
struct WidgetMarkCount: Sendable {

    struct Marks: Codable, Equatable, Sendable {
        var count: Int
        let first: Date
    }

    private let url: URL

    init(directory: URL = WidgetSharing.sharedDirectory) {
        url = directory.appending(path: "widget-marks.json")
    }

    /// Nil until the first one.
    func read() -> Marks? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Marks.self, from: data)
    }

    func record(at date: Date) {
        var marks = read() ?? Marks(count: 0, first: date)
        marks.count += 1
        guard let data = try? JSONEncoder().encode(marks) else { return }
        try? data.write(to: url, options: .atomic)
    }

    func clear() {
        try? FileManager.default.removeItem(at: url)
    }
}

/// Answers that mean "later", not "no": request timeout, too early, too many
/// requests. One list for the app's queue and the widget's mark (#412), which
/// used to disagree about 425.
enum RetryLater {
    static let statuses: Set<Int> = [408, 425, 429]
}

/// What became of a mark made from the widget.
enum WidgetMarkOutcome: Equatable {
    /// The server has it.
    case sent
    /// Stored locally; the app will send it.
    case queued
    /// Nothing was recorded: the server refused it and the episode really is
    /// still next, or the row had already moved past it.
    case refused

    /// What an HTTP status means for a mark.
    ///
    /// The split that matters is queue-or-refuse, and it is not "2xx versus the
    /// rest". A 401 is an expired session, a 429 is a rate limit and a 503 is a
    /// bad minute: all three are worth another attempt by the app, and treating
    /// them as refusals would throw away a mark the user was told had landed.
    /// So is a 409, which this server answers when the very same mark is
    /// being filed at that moment: the app's next try finds it done.
    /// A 404 or a 400 is the server disagreeing about the request itself, and
    /// retrying that for ever is how a queue wedges.
    init(status: Int) {
        switch status {
        case 200..<300: self = .sent
        case 401, 409, 500...: self = .queued
        case _ where RetryLater.statuses.contains(status): self = .queued
        default: self = .refused
        }
    }
}
