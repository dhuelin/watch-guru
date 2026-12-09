import Foundation
import Observation
import WatchGuruAPI

@Observable
@MainActor
final class TitleDetailModel {

    private(set) var state: ViewState<TitleResponse> = .loading
    /// Nil for films, and for series with no aired episodes.
    private(set) var progress: TitleProgress?
    private(set) var isMarking = false
    /// Nil for films, which have no seasons.
    private(set) var seasons: SeasonsResponse?
    /// Which season is open. Defaults to the one holding the next episode.
    var expandedSeason: Int?
    /// What happened to the last film viewing logged here, if any.
    private(set) var filmLog: FilmLog?
    /// The episode just marked with the big button, for the sheet that
    /// follows it. Nil when no sheet should show.
    var loggedEpisode: LoggedEpisode?

    /// Whether new episodes of this series are announced, or nil for no switch.
    ///
    /// Nil for a film, and for a series whose settings could not be read: a
    /// switch whose position is a guess is worse than no switch. Anything
    /// else is true unless the user has said otherwise, because that is the
    /// server's default — it keeps a row only for a series somebody muted.
    ///
    /// This screen is the only place a series can be muted. The settings
    /// screen lists the rows the server holds, and an un-muted series has no
    /// row, so it can only ever undo what is done here.
    private(set) var notifyNewEpisodes: Bool?

    private let client: WatchGuruClient
    private let offline: OfflineClient
    private let titleId: Int64
    /// Called after a mark the server accepted, so other screens can catch up.
    var onWatched: (() -> Void)?

    init(client: WatchGuruClient, offline: OfflineClient, titleId: Int64) {
        self.client = client
        self.offline = offline
        self.titleId = titleId
    }

    func load() async {
        do {
            // Hoisted rather than inlined into the case. Inline, the region
            // based isolation checker gives up with "pattern that the ...
            // checker does not understand how to check. Please file a bug" --
            // a compiler limitation rather than a fault here, and a local is
            // the standard way around it. HomeModel and LibraryModel already
            // did this, which is why they compiled.
            let title = try await client.title(titleId)
            state = .content(title)
        } catch {
            state = .failed(error)
        }
        await refreshProgress()
        await refreshSeasons()
        await refreshNotification()
    }

    /// Reads this series' notification setting.
    ///
    /// One extra request, and only for a series: a film has no next episode
    /// to be told about. The setting is not on the title response because it
    /// is a property of the user, not the title, and putting it there would
    /// add a per-user field to an otherwise shared, cacheable resource.
    private func refreshNotification() async {
        guard state.value?.titleType == .tvSeries else { return }
        do {
            let settings = try await client.notificationSettings()
            // Absent means un-muted, which is the default: the server keeps
            // a row only for a series the user has turned off.
            notifyNewEpisodes = Self.setting(for: titleId, in: settings)
        } catch {
            notifyNewEpisodes = nil
        }
    }

    /// Mutes or un-mutes new-episode notifications for this series.
    func setNotifyNewEpisodes(_ on: Bool) async {
        let previous = notifyNewEpisodes
        do {
            let settings = try await client.setSeriesNotification(
                titleId: titleId, newEpisodes: on)
            notifyNewEpisodes = Self.setting(for: titleId, in: settings)
        } catch {
            // Put it back rather than leaving a switch that says something
            // the server does not.
            notifyNewEpisodes = previous
        }
    }

    /// One series' setting, defaulting to on when the server holds no row.
    ///
    /// Shared by the read and the write so they cannot disagree about what
    /// an absent row means.
    static func setting(
        for titleId: Int64,
        in settings: NotificationSettingsResponse
    ) -> Bool {
        settings.series.first { $0.titleId == titleId }?.newEpisodes ?? true
    }

    /// Toggles one episode's watched state.
    ///
    /// Unmarking matters more than it sounds: ticking the row below the one you
    /// meant is the most common mistake in a list of near-identical episodes.
    func toggleEpisode(_ episode: EpisodeResponse) async {
        guard episode.aired, !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        let succeeded: Bool
        if episode.watched {
            succeeded = await offline.unmarkEpisode(episodeId: episode.id) == .sent
        } else {
            succeeded = await offline.markEpisodeWatched(episodeId: episode.id, titleId: titleId) == .sent
        }

        if succeeded {
            onWatched?()
            await refreshProgress()
            await refreshSeasons()
        }
    }

    /// Marks everything up to and including one episode.
    ///
    /// What people reach for when logging a series they finished years ago.
    /// One request, idempotent on the server, so a mis-tap costs nothing.
    func markUpTo(_ episode: EpisodeResponse) async {
        guard episode.aired, !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        if await offline.markWatchedUpTo(episodeId: episode.id) == .sent {
            onWatched?()
            await refreshProgress()
            await refreshSeasons()
        }
    }

    /// Records a film as watched, on the day the user names.
    ///
    /// The only way a film reaches the history: there is no episode to tick.
    /// A date rather than an instant, with the current time of day attached, so
    /// "I saw this last Tuesday" is expressible without asking anyone what time
    /// it was. Today is a date like any other here.
    ///
    /// The outcome is reported as it happened — sent, or queued for later —
    /// because on a train the honest answer is the second one, and a screen
    /// that says "watched" either way is lying about where the record is.
    func logFilmWatched(on day: Date) async {
        guard !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        let watchedAt = Self.atTimeOfDay(on: day)
        switch await offline.logFilmWatched(titleId: titleId, watchedAt: watchedAt) {
        case .sent:
            filmLog = .logged(day)
            onWatched?()
        case .queued: filmLog = .queued(day)
        case .failed(let failure): filmLog = .failed(failure)
        }
    }

    /// Adds this title to the library.
    ///
    /// Reloads afterwards rather than guessing the entry: the server assigns
    /// the item id everything else on this screen writes to, and inventing one
    /// locally would give the rating control something to change that does not
    /// exist.
    func addToLibrary(_ title: TitleResponse) async {
        guard !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        let request = AddToWatchlist(
            providerId: title.providerId,
            titleType: AddToWatchlist.TitleType(rawValue: title.titleType.rawValue) ?? .movie
        )
        if case .failed = await offline.addToLibrary(request) { return }
        await load()
    }

    func setStatus(itemId: Int64, status: UpdateWatchlistItem.Status) async {
        await updateEntry(itemId: itemId, UpdateWatchlistItem(status: status))
    }

    /// Records what the user thought of it, out of ten.
    ///
    /// Ten rather than five stars because that is the scale the column has held
    /// since the first migration, and the one the TMDB and IMDb figures beside
    /// it are on — three scales on one screen is two too many.
    ///
    /// - Parameter rating: 1 to 10, or nil to remove the rating.
    func setRating(itemId: Int64, rating: Int?) async {
        await updateEntry(itemId: itemId, Self.ratingUpdate(rating))
    }

    /// Nil becomes `clearRating` rather than a nil rating: the generated client
    /// drops nil fields, and the server reads a missing rating as "unchanged".
    nonisolated static func ratingUpdate(_ rating: Int?) -> UpdateWatchlistItem {
        guard let rating else { return UpdateWatchlistItem(clearRating: true) }
        return UpdateWatchlistItem(rating: Double(rating))
    }

    func removeFromLibrary(itemId: Int64) async {
        guard !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        if case .failed = await offline.removeFromLibrary(itemId: itemId) { return }
        await load()
    }

    private func updateEntry(itemId: Int64, _ update: UpdateWatchlistItem) async {
        guard !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        if case .failed = await offline.updateLibraryItem(itemId: itemId, update) { return }
        await load()
    }

    /// Dismisses the confirmation, so it does not outlive the moment.
    func clearFilmLog() {
        filmLog = nil
    }

    /// The chosen day, at the current time of day.
    ///
    /// Not midnight: a viewing filed at 00:00 sits at the top of its day on a
    /// screen that orders by time, above things genuinely watched that morning.
    private static func atTimeOfDay(on day: Date, now: Date = .now, calendar: Calendar = .current) -> Date {
        let time = calendar.dateComponents([.hour, .minute, .second], from: now)
        return calendar.date(
            bySettingHour: time.hour ?? 12,
            minute: time.minute ?? 0,
            second: time.second ?? 0,
            of: day) ?? day
    }

    private func refreshSeasons() async {
        seasons = try? await client.seasons(titleId: titleId)

        if expandedSeason == nil, let seasons {
            // Open the season holding the next episode, so the thing the user
            // came to do is already on screen.
            let next = progress?.nextEpisodeId
            expandedSeason = seasons.seasons
                .first { season in season.episodes.contains { $0.id == next } }?.seasonNumber
                ?? seasons.seasons.first { $0.seasonNumber > 0 }?.seasonNumber
        }
    }

    /// Records the next unwatched episode as watched.
    ///
    /// This is the interaction the product is judged on, so it has to feel
    /// certain: the button reports itself busy immediately, and progress is
    /// re-read from the server rather than guessed at — the server owns what
    /// "next" means, and the two must not disagree.
    func markNextEpisodeWatched() async {
        guard let progress, let next = progress.nextEpisodeId, !isMarking else { return }

        isMarking = true
        // Read before the mark: afterwards progress points at the episode
        // after this one.
        let code = progress.nextEpisodeCode
        let name = progress.nextEpisodeName
        let outcome = await offline.markEpisodeWatched(episodeId: next, titleId: titleId)
        // Busy until progress has moved on: before that the big button still
        // names the episode just logged, and a second tap would log it twice.
        // The rating on the sheet has its own busy state, so it answers
        // throughout.
        if case .failed = outcome { isMarking = false; return }

        // The sheet opens as soon as the mark is in, and holds its own copy
        // of the title's name and rating: the screen behind it reloads after
        // a rating, and a reload that fails offline must not empty the sheet.
        // From the sheet's last copy when one is open, so a failed reload in
        // between cannot blank it on Next either.
        let previous = loggedEpisode
        let title = state.value
        let sent = outcome == .sent
        loggedEpisode = LoggedEpisode(
            code: code,
            name: name,
            titleName: previous?.titleName ?? title?.primaryTitle ?? "",
            itemId: previous?.itemId ?? title?.library?.itemId,
            rating: previous.map(\.rating) ?? title?.library?.rating.map { Int($0.rounded()) },
            watchedAt: .now,
            queued: !sent,
            // Kept until the new figure arrives, so the line does not blink.
            streak: previous?.streak)

        guard sent else { isMarking = false; return }
        onWatched?()
        // The episode list as well: its row and its season's "5 of 6"
        // went stale otherwise, beside a progress bar that had moved on.
        await refreshProgress()
        loggedEpisode?.next = self.progress.flatMap { progress in
            progress.nextEpisodeCode.map { LoggedEpisode.Next(code: $0, name: progress.nextEpisodeName) }
        }
        isMarking = false
        await refreshSeasons()
        if let streak = await streak() { loggedEpisode?.streak = streak }
    }

    /// Whether a rating from the sheet is on its way.
    private(set) var isRating = false

    /// Rates the series from the sheet after a mark.
    ///
    /// The sheet shows the new value at once rather than after the reload
    /// behind it, which offline would never come, and puts the old one back
    /// if the write is refused.
    func rateFromSheet(_ rating: Int?, previous: Int?) async {
        guard let itemId = loggedEpisode?.itemId, !isRating else { return }
        loggedEpisode?.rating = rating

        isRating = true
        defer { isRating = false }
        if case .failed = await offline.updateLibraryItem(itemId: itemId, Self.ratingUpdate(rating)) {
            loggedEpisode?.rating = previous
            return
        }
        await load()
    }

    /// The streak the sheet congratulates, or nil when it could not be read.
    ///
    /// Streaks are whole-history whatever the period, so the smallest one is
    /// asked for: the figure wanted here is the same, for less work.
    private func streak() async -> LoggedEpisode.Streak? {
        guard let stats = try? await client.stats(months: 1, period: .month) else { return nil }
        return LoggedEpisode.Streak(current: stats.currentStreakDays, longest: stats.longestStreakDays)
    }

    /// Re-reads progress and episodes after a mark made somewhere else, such
    /// as the Up Next card beside this screen on an iPad.
    func refreshWatched() async {
        await refreshProgress()
        await refreshSeasons()
    }

    private func refreshProgress() async {
        // A film has no episode progress, and the endpoint says so with a 404
        // rather than an error worth showing anyone.
        progress = try? await client.progress(titleId: titleId)
    }
}

extension TitleDetailModel {

    /// The outcome of logging a film, as it actually went.
    enum FilmLog: Equatable {
        /// The server has it.
        case logged(Date)
        /// Stored locally; it will be sent when there is a network.
        case queued(Date)
        /// The server refused it, and the user needs to know.
        case failed(APIFailure)
    }

    /// One episode just logged, as the sheet after the big button shows it.
    ///
    /// A snapshot rather than a view of the screen behind it, so the sheet
    /// stays whole whatever that screen is doing.
    struct LoggedEpisode: Identifiable, Equatable {
        struct Streak: Equatable {
            let current: Int
            let longest: Int
        }

        struct Next: Equatable {
            let code: String
            let name: String?
        }

        var code: String?
        var name: String?
        var titleName: String
        /// Nil when the title is not in the library, so there is nothing to rate.
        var itemId: Int64?
        var rating: Int?
        var watchedAt: Date
        /// Stored on the device, waiting for a network.
        var queued: Bool
        /// The episode after this one, once the server has said what it is.
        var next: Next?
        var streak: Streak?

        /// Constant, so "Next" updates the open sheet instead of closing it
        /// and opening another.
        var id: String { "log" }
    }
}
