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
    /// Which season's episodes are shown. Defaults to the one holding the
    /// next episode.
    var selectedSeason: Int?
    /// What happened to the last film viewing logged here, if any.
    private(set) var filmLog: FilmLog?
    /// The episode just marked with the big button, for the sheet that
    /// follows it. Nil when no sheet should show.
    var loggedEpisode: LoggedEpisode?
    /// The offer to fill in the gap before an episode just ticked, or nil.
    ///
    /// Set when someone marks an episode with unwatched ones before it: most
    /// often they started tracking mid-series and saw the rest elsewhere.
    /// An offer rather than a silent sweep, because skipping episodes on
    /// purpose is real too (a filler arc, a recap).
    var catchUpOffer: CatchUpOffer?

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

    /// What iOS allows, read with the setting (#225). The bell shows on only
    /// when both say yes: a series set to notify on a phone that refuses
    /// notifications notifies nobody, and a lit bell there was a promise the
    /// app could not keep.
    private(set) var systemNotifications: PushTokens.Permission?

    /// What the bell shows, or nil for no bell.
    var bellOn: Bool? {
        notifyNewEpisodes.map { $0 && systemNotifications == .allowed }
    }

    /// Set when the bell was turned on but iOS refuses notifications, for the
    /// alert that sends the user to Settings.
    var showNotificationsOffInSettings = false

    private let client: WatchGuruClient
    private let offline: OfflineClient
    private let titleId: Int64
    /// Called after a mark the server accepted, so other screens can catch up.
    var onWatched: (() -> Void)?
    /// Where a mark offers its undo (#224). Nil in previews.
    var undo: UndoCenter?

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

    /// Re-reads what iOS allows, on coming back from the Settings app.
    func refreshSystemNotifications() async {
        guard notifyNewEpisodes != nil else { return }
        systemNotifications = await PushTokens.shared.permission()
    }

    /// Reads this series' notification setting.
    ///
    /// One extra request, and only for a series: a film has no next episode
    /// to be told about. The setting is not on the title response because it
    /// is a property of the user, not the title, and putting it there would
    /// add a per-user field to an otherwise shared, cacheable resource.
    private func refreshNotification() async {
        guard state.value?.titleType == .tvSeries else { return }
        systemNotifications = await PushTokens.shared.permission()
        do {
            let settings = try await client.notificationSettings()
            // Absent means un-muted, which is the default: the server keeps
            // a row only for a series the user has turned off.
            notifyNewEpisodes = Self.setting(for: titleId, in: settings)
        } catch {
            notifyNewEpisodes = nil
        }
    }

    /// The bell (#225): asks iOS first when turning on, in context, the
    /// moment the user has said they want to hear about this series.
    ///
    /// Never asked yet: the system prompt, and the series is set to notify
    /// only if the user allows. Refused before: only Settings can change that,
    /// so the alert offers to go there rather than appearing to do nothing.
    func setBell(_ on: Bool) async {
        guard on else { await setNotifyNewEpisodes(false); return }
        switch await PushTokens.shared.permission() {
        case .notAsked:
            let granted = await PushTokens.shared.requestAuthorization()
            systemNotifications = granted ? .allowed : .denied
            guard granted else { return }
        case .denied:
            systemNotifications = .denied
            showNotificationsOffInSettings = true
            return
        case .allowed:
            systemNotifications = .allowed
        }
        if notifyNewEpisodes != true { await setNotifyNewEpisodes(true) }
    }

    /// Asks iOS once a series joins the library, the moment notifications
    /// about it start to mean something (HIG: ask in context). Does nothing
    /// if iOS has asked before, so it is at most one prompt per install.
    private func askForNotificationsIfNeverAsked() async {
        guard state.value?.titleType == .tvSeries,
              await PushTokens.shared.permission() == .notAsked else { return }
        let granted = await PushTokens.shared.requestAuthorization()
        systemNotifications = granted ? .allowed : .denied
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
    /// - Parameter offerCatchUp: false from the episode sheet, where the
    ///   banner would sit hidden behind it.
    func toggleEpisode(_ episode: EpisodeResponse, offerCatchUp: Bool = true) async {
        guard episode.aired, !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        let succeeded: Bool
        var offer: CatchUpOffer?
        catchUpOffer = nil
        if episode.watched {
            let written = await offline.unmarkEpisode(episodeId: episode.id)
            succeeded = written == .sent
            if case .failed = written {} else { UsageAnalytics.log(.episodeUnwatched) }
        } else {
            // Counted before the write, from the list the user is looking at:
            // a queued mark has no fresh list to count from afterwards.
            let earlier = Self.earlierUnwatched(before: episode, in: seasons?.seasons ?? [])
            let written = await offline.markEpisodeWatched(episodeId: episode.id, titleId: titleId, source: .details)
            succeeded = written == .sent
            if case .failed = written {} else {
                offerUndo(UndoMessages.marked(episode.code, of: titleName), unmarking: [episode.id])
                if earlier > 0 { offer = CatchUpOffer(episode: episode, earlier: earlier) }
            }
        }

        if succeeded {
            onWatched?()
            await refreshProgress()
            await refreshSeasons()
            await refreshEntry()
        }
        // Only now, with the write finished, so the offer never shows while
        // its button would be disabled.
        if !episode.watched && offerCatchUp { catchUpOffer = offer }
    }

    /// Marks everything up to and including one episode.
    ///
    /// What people reach for when logging a series they finished years ago.
    /// One request, idempotent on the server, so a mis-tap costs nothing.
    func markUpTo(_ episode: EpisodeResponse) async {
        guard episode.aired, !isMarking else { return }
        // Whatever gap the offer was about, this fills it or moves it.
        catchUpOffer = nil

        isMarking = true
        defer { isMarking = false }

        // What this will tick, read before the write, so an undo unticks
        // exactly these and leaves what was watched before alone.
        let ticking = Self.unwatchedUpTo(episode, in: seasons?.seasons ?? [])
        let written = await offline.markWatchedUpTo(episodeId: episode.id, titleId: titleId)
        if case .failed = written { return }
        offerUndo(UndoMessages.marked(count: ticking.count, of: titleName), unmarking: ticking)
        if written == .sent {
            onWatched?()
            await refreshProgress()
            await refreshSeasons()
            await refreshEntry()
        }
    }

    /// Marks every aired episode of one season, and no other season.
    ///
    /// For someone who watched a season elsewhere, or binged it before
    /// logging. Earlier seasons are left alone, but if they have gaps the
    /// same offer as after ticking one episode follows, counted from the
    /// season's first episode.
    func markSeason(_ season: SeasonResponse) async {
        guard !isMarking, Self.canMarkSeason(season) else { return }

        isMarking = true
        defer { isMarking = false }
        catchUpOffer = nil

        let first = season.episodes.filter(\.aired).min { $0.episodeNumber < $1.episodeNumber }
        let earlier = first.map { Self.earlierUnwatched(before: $0, in: seasons?.seasons ?? []) } ?? 0
        let ticking = season.episodes.filter { $0.aired && !$0.watched }.map(\.id)
        let written = await offline.markSeasonWatched(titleId: titleId, seasonNumber: season.seasonNumber)
        if case .failed = written {} else {
            offerUndo(UndoMessages.marked(count: ticking.count, of: titleName), unmarking: ticking)
        }
        if written == .sent {
            onWatched?()
            await refreshProgress()
            await refreshSeasons()
            await refreshEntry()
        }
        if case .failed = written {} else if let first, earlier > 0 {
            catchUpOffer = CatchUpOffer(episode: first, earlier: earlier)
        }
    }

    /// The series' name for an undo message, empty until it has loaded.
    private var titleName: String { state.value?.primaryTitle ?? "" }

    /// Offers to untick episodes just ticked (#224).
    ///
    /// - Parameter then: runs once the undo has gone through, on this model.
    private func offerUndo(
        _ message: String,
        unmarking ids: [Int64],
        then: (@MainActor () -> Void)? = nil
    ) {
        guard !ids.isEmpty, let undo else { return }
        let offline = offline
        undo.offer(message) {
            let worked = await offline.unmark(ids)
            if worked { then?() }
            return worked
        }
    }

    /// The aired, unwatched episodes of the main run up to and including one
    /// episode: what "mark all up to here" ticks. Specials (season 0) are
    /// left out, as the server leaves them out.
    nonisolated static func unwatchedUpTo(_ target: EpisodeResponse, in seasons: [SeasonResponse]) -> [Int64] {
        seasons.flatMap(\.episodes).filter { episode in
            episode.seasonNumber > 0 && episode.aired && !episode.watched
                && (episode.seasonNumber < target.seasonNumber
                    || (episode.seasonNumber == target.seasonNumber && episode.episodeNumber <= target.episodeNumber))
        }.map(\.id)
    }

    /// One episode as the latest season list has it, or nil.
    func episode(id: Int64) -> EpisodeResponse? {
        seasons?.seasons.lazy.flatMap(\.episodes).first { $0.id == id }
    }

    /// Whether a season has anything left to mark: an aired episode not yet watched.
    nonisolated static func canMarkSeason(_ season: SeasonResponse) -> Bool {
        season.episodes.contains { $0.aired && !$0.watched }
    }

    /// Takes up the offer: marks everything before the episode just ticked.
    func acceptCatchUp() async {
        guard let offer = catchUpOffer else { return }
        catchUpOffer = nil
        await markUpTo(offer.episode)
    }

    /// How many aired, unwatched episodes of the main run come before this one.
    ///
    /// The same set "mark all up to here" fills on the server: specials are
    /// left out, both as the episode ticked and among those before it, and
    /// order is season then episode number rather than air date.
    nonisolated static func earlierUnwatched(
        before episode: EpisodeResponse,
        in seasons: [SeasonResponse]
    ) -> Int {
        guard episode.seasonNumber > 0 else { return 0 }
        return seasons
            .filter { $0.seasonNumber > 0 }
            .flatMap(\.episodes)
            .filter { other in
                other.aired && !other.watched
                    && (other.seasonNumber < episode.seasonNumber
                        || (other.seasonNumber == episode.seasonNumber
                            && other.episodeNumber < episode.episodeNumber))
            }
            .count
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
            // The server moved the library entry to Completed with this
            // viewing; re-read it so the status row says so now, not on the
            // next visit.
            await load()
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
        if case .failed = await offline.addToLibrary(request, source: .details) { return }
        await load()
        await askForNotificationsIfNeverAsked()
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

        let shown = state.value
        if case .failed = await offline.removeFromLibrary(
            itemId: itemId,
            mediaType: UsageAnalytics.MediaType(raw: shown?.titleType.rawValue ?? ""),
            wasOnWatchlist: shown?.library?.status == .watchlist
        ) { return }
        await load()
    }

    private func updateEntry(itemId: Int64, _ update: UpdateWatchlistItem) async {
        guard !isMarking else { return }

        isMarking = true
        defer { isMarking = false }

        let type = state.value.map { UsageAnalytics.MediaType(raw: $0.titleType.rawValue) }
        if case .failed = await offline.updateLibraryItem(
            itemId: itemId, update, mediaType: type, source: .details) { return }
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

        if selectedSeason == nil, let seasons {
            // Open the season holding the next episode, so the thing the user
            // came to do is already on screen.
            let next = progress?.nextEpisodeId
            selectedSeason = seasons.seasons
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
        catchUpOffer = nil

        isMarking = true
        // Read before the mark: afterwards progress points at the episode
        // after this one.
        let code = progress.nextEpisodeCode
        let name = progress.nextEpisodeName
        let outcome = await offline.markEpisodeWatched(episodeId: next, titleId: titleId, source: .details)
        // Busy until progress has moved on: before that the big button still
        // names the episode just logged, and a second tap would log it twice.
        // The rating on the sheet has its own busy state, so it answers
        // throughout.
        if case .failed = outcome { isMarking = false; return }
        if let code {
            // Undoing closes the log sheet for this episode: a rating or note
            // saved afterwards would describe a viewing that no longer exists.
            offerUndo(UndoMessages.marked(code, of: state.value?.primaryTitle ?? ""), unmarking: [next]) { [weak self] in
                if self?.loggedEpisode?.episodeId == next { self?.loggedEpisode = nil }
            }
        }

        // The sheet opens as soon as the mark is in, and holds its own copy
        // of the title's name and rating: the screen behind it reloads after
        // a rating, and a reload that fails offline must not empty the sheet.
        // From the sheet's last copy when one is open, so a failed reload in
        // between cannot blank it on Next either.
        let previous = loggedEpisode
        let title = state.value
        let sent = outcome == .sent
        loggedEpisode = LoggedEpisode(
            episodeId: next,
            code: code,
            name: name,
            titleName: previous?.titleName ?? title?.primaryTitle ?? "",
            watchedAt: .now,
            queued: !sent,
            // Kept until the new figure arrives, so the line does not blink.
            streak: previous?.streak)
        // What was said about the episode before this one goes to the server
        // in the background: Next must not wait on it.
        if let previous { saveReview(previous) }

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
        // Before the streak: the status row should not wait on statistics.
        await refreshEntry()
        if let streak = await streak() { loggedEpisode?.streak = streak }
    }

    /// Whether reviews are being sent; one write at a time.
    private var isSendingReviews = false
    /// Sheets that closed or moved on with a review the server may not have.
    private var closedReviews: [LoggedEpisode] = []

    /// Sends what a sheet says about its episode: rating, mood and note,
    /// replaced together on the latest viewing of it. Returns at once.
    ///
    /// For the open sheet, what is sent is whatever it says when the write
    /// goes out, and the loop goes round again until the server has the
    /// latest, so a quick change and change back cannot leave the first on
    /// the server. A sheet that has closed is sent from its last snapshot.
    /// Writes go one at a time, in order; repeating a write is harmless.
    func saveReview(_ logged: LoggedEpisode) {
        if loggedEpisode?.isSameViewing(as: logged) != true {
            closedReviews.append(logged)
        }
        guard !isSendingReviews else { return }
        isSendingReviews = true
        Task {
            await sendReviews()
            isSendingReviews = false
        }
    }

    private func sendReviews() async {
        while true {
            let target: LoggedEpisode
            let closed: Bool
            if let first = closedReviews.first {
                target = first
                closed = true
            } else if let open = loggedEpisode {
                target = open
                closed = false
            } else {
                return
            }
            let review = target.review
            guard !target.queued, !review.hasSameContent(as: target.savedReview) else {
                if closed { closedReviews.removeFirst(); continue }
                return
            }
            let body = ReviewWatch(mood: review.mood, note: review.trimmedNote, rating: review.rating)
            let saved: Bool
            do {
                _ = try await client.reviewEpisodeWatch(episodeId: target.episodeId, body)
                saved = true
            } catch {
                saved = false
            }
            if closed {
                // Nowhere left to show a failure; the viewing itself is logged.
                closedReviews.removeFirst()
            } else if loggedEpisode?.isSameViewing(as: target) == true {
                if saved {
                    loggedEpisode?.savedReview = review
                    loggedEpisode?.reviewFailed = false
                } else {
                    loggedEpisode?.reviewFailed = true
                    return
                }
            } else if saved {
                // The sheet moved on while this was in flight; its snapshot in
                // the closed list still holds the older saved state, and is
                // simply sent again.
                continue
            }
        }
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
        await refreshEntry()
    }

    /// Re-reads the title for its library entry after episodes were marked
    /// (#407). The server moves a series between Watchlist, Watching and
    /// Watched as episodes are ticked, and from #487 adds it to the library
    /// with its first mark; without this the screen went on saying "You are
    /// not tracking this yet." above "1 of 10 episodes".
    ///
    /// Quiet: a read that fails leaves the screen as it is. And only if
    /// nothing else wrote the title meanwhile: a status change, a rating or
    /// a removal made while this was in flight reloads the title itself, and
    /// this answer would be the older of the two.
    private func refreshEntry() async {
        guard let shown = state.value,
              Self.entryMayHaveMoved(status: shown.library?.status, progress: progress),
              let title = try? await client.title(titleId),
              state.value == shown else { return }
        state = .content(title)
    }

    /// Whether marking episodes can have changed the library entry. Not for
    /// a series being watched with episodes both ticked and left: that is
    /// Watching before and after, and ticking through a season should not
    /// cost a request per episode to learn it.
    nonisolated static func entryMayHaveMoved(
        status: LibraryEntry.Status?,
        progress: TitleProgress?
    ) -> Bool {
        guard status == .watching, let progress else { return true }
        return progress.nextEpisodeId == nil || progress.watchedEpisodes == 0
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

    /// An episode just ticked, and how many before it are still unwatched.
    struct CatchUpOffer: Equatable {
        let episode: EpisodeResponse
        let earlier: Int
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

        /// What the person thought of an episode, as the sheet holds it.
        struct Review: Equatable {
            /// 1 to 10, shown as five half-stars.
            var rating: Int?
            var mood: ReviewWatch.Mood?
            var note = ""

            /// The server's limit, in UTF-16 units as it counts them.
            static let maxNote = 500

            /// The note as sent: trimmed, and nil when empty.
            var trimmedNote: String? {
                let trimmed = Self.capped(note.trimmingCharacters(in: .whitespacesAndNewlines))
                return trimmed.isEmpty ? nil : trimmed
            }

            /// Whether the server would store the same thing for both.
            func hasSameContent(as other: Review) -> Bool {
                rating == other.rating && mood == other.mood && trimmedNote == other.trimmedNote
            }

            /// Cut to the limit without splitting a character.
            static func capped(_ text: String) -> String {
                var text = text
                while text.utf16.count > maxNote { text.removeLast() }
                return text
            }
        }

        let episodeId: Int64
        var code: String?
        var name: String?
        var titleName: String
        var watchedAt: Date
        /// What the sheet shows, and what the server last accepted.
        var review = Review()
        var savedReview = Review()
        var reviewFailed = false
        /// Stored on the device, waiting for a network.
        var queued: Bool
        /// The episode after this one, once the server has said what it is.
        var next: Next?
        var streak: Streak?

        func isSameViewing(as other: LoggedEpisode) -> Bool {
            episodeId == other.episodeId && watchedAt == other.watchedAt
        }

        /// Constant, so "Next" updates the open sheet instead of closing it
        /// and opening another.
        var id: String { "log" }
    }
}
