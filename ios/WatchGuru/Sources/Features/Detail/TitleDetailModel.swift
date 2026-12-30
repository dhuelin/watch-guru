import Foundation
import Observation
import WatchGuruAPI

@Observable
@MainActor
final class TitleDetailModel {

    private(set) var state: ViewState<TitleResponse> = .loading
    /// Whether the title screen is in front. A refusal can arrive once it has
    /// been left, and then has to say which title it was about (#562).
    var inFront = true
    /// The title's name for a refusal, or nothing while the screen shows it.
    private var awayTitle: String { inFront ? "" : state.value?.primaryTitle ?? "" }
    /// Nil for films, and for series with no aired episodes.
    private(set) var progress: TitleProgress?
    /// Whether the next episode or a film is being logged: the two where a
    /// second tap would record a second viewing. Nothing else on the screen
    /// waits for it (#414).
    private(set) var isMarking = false
    /// Marks made on this screen, for the haptic that goes with the tap.
    private(set) var marksMade = 0
    /// Whether the title is on its way into the library, without an entry yet.
    private(set) var adding = Adding.no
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
    /// Nil for a film, while notifications cannot arrive or are off for the
    /// account, and for a series whose settings could not be read: a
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
    /// Called after a change that was sent or kept for later, so that Up Next
    /// and the Library can catch up.
    var onChanged: (() -> Void)?
    /// Where a mark offers its undo (#224), and a refused change says so.
    /// Nil in previews.
    var undo: UndoCenter?

    // What is on screen is always these three, in this order (#413, #414):
    // what the server said last, the changes made since that it does not
    // reflect, and the changes on their way. So a change shows with the tap,
    // one that is refused takes only itself back, and one that has to wait
    // for a connection stays.

    /// What the server said last; nil until it has said anything.
    @ObservationIgnored private var said: TitlePage?
    /// Changes sent or kept for later since `said` was asked for.
    @ObservationIgnored private var kept: [TitleChange] = []
    /// Changes made and not settled yet, in the order they were made.
    @ObservationIgnored private var underway: [TitleChange] = []
    /// Whether something shown here waits in the queue.
    @ObservationIgnored private var waits = false
    /// Whether the screens behind this one show something older.
    @ObservationIgnored private var untold = false

    /// The read in flight, so that a newer one can cancel it: the older
    /// answer could land last and put back, say, the offers of the country
    /// the user has just left.
    @ObservationIgnored private var reading: Task<Void, Never>?
    /// What `reading` reads.
    @ObservationIgnored private var inHand = Read.nothing
    /// How much has to be read again; kept until a read has worked.
    @ObservationIgnored private var owed = Read.nothing
    /// Whether the queue sent something of this title during `reading`.
    @ObservationIgnored private var overtaken = false
    /// Whether the connection came back during `reading`.
    @ObservationIgnored private var onceMore = false
    /// How often a status and a rating have been accepted.
    @ObservationIgnored private var choices: [TitleChange.Choice: Int] = [:]

    private enum Read: Int {
        case nothing, watched, everything

        static func most(_ reads: Read...) -> Read {
            reads.max { $0.rawValue < $1.rawValue } ?? .nothing
        }
    }

    /// Set anew each time this film is rated 4 stars or more, and nil after
    /// any other rating: a moment to ask for a rating of the app (#430).
    private(set) var filmRatedHigh: UUID?
    /// The newest rating given here: an answer to an older one is no moment.
    private var newestRating: UUID?

    init(client: WatchGuruClient, offline: OfflineClient, titleId: Int64) {
        self.client = client
        self.offline = offline
        self.titleId = titleId
    }

    /// Reads the title and everything about it.
    func load() async {
        await read(.everything)?.value
    }

    /// Re-reads progress and episodes after something changed elsewhere: a
    /// mark on the Up Next card beside this screen on an iPad, an undo, or
    /// the queue that has been sent.
    func refreshWatched() async {
        // A status or a rating may have been among what waited, and the
        // episodes alone would bring back the entry from before it.
        await read(waits || kept.contains(where: \.changesEntry) ? .everything : .watched)?.value
    }

    /// The app is back in front, or the connection is back: whatever could
    /// not be read before is read now.
    ///
    /// Without this, a title whose reload was lost in a tunnel stayed on what
    /// the app had worked out for itself until the screen was left.
    func makeUpForReads() async {
        if owed != .nothing {
            await read(owed)?.value
        } else if inHand != .nothing {
            // Begun before the connection was back: it may still fail.
            onceMore = true
        }
    }

    /// Returns once nothing is being read any more. For tests, which have no
    /// other way to know that the screen has caught up.
    func settled() async {
        while let current = reading {
            await current.value
            if reading == current { return }
        }
    }

    /// Reads what the server has, once every change made here is settled: an
    /// answer from before one of them would only have to be read again.
    ///
    /// Not cancelled with its caller: the screen going away for a moment
    /// (#298) must not leave an error page behind.
    ///
    /// - Returns: the read, or nil while a change is on its way; the last
    ///   one to settle then starts it.
    @discardableResult
    private func read(_ what: Read) -> Task<Void, Never>? {
        guard underway.isEmpty else {
            owed = Read.most(owed, what)
            return nil
        }
        reading?.cancel()
        // With what the cancelled one was reading, if it had not finished.
        let now = Read.most(owed, what, inHand)
        inHand = now
        owed = .nothing
        overtaken = false
        onceMore = false
        let task = Task {
            let done = said == nil ? await readFirst() : await readAgain(everything: now == .everything)
            guard !Task.isCancelled else { return }
            if !done { owed = Read.most(owed, now) }
            inHand = .nothing
            if !done, onceMore {
                read(owed)
            } else if done, overtaken, !waits {
                // While more waits here, the end of the queue brings it.
                read(.everything)
            }
        }
        reading = task
        return task
    }

    /// The first read, shown piece by piece as it arrives.
    private func readFirst() async -> Bool {
        let waiting = await offline.waiting()
        let title: TitleResponse
        do {
            title = try await client.title(titleId)
        } catch {
            guard !Task.isCancelled else { return false }
            state = .failed(error)
            return false
        }
        guard await take(TitlePage(title: title), waiting: waiting, made: 0) else { return false }
        // A film has neither episodes nor a next one to be told about.
        guard title.titleType == .tvSeries else { return true }
        // All three at once: none needs another's answer.
        async let bell: Void = refreshNotification()
        async let readingSeasons = try? client.seasons(titleId: titleId)
        let progress = try? await client.progress(titleId: titleId)
        guard await take(TitlePage(title: title, progress: progress), waiting: waiting, made: 0) else { return false }
        let seasons = await readingSeasons
        guard await take(TitlePage(title: title, progress: progress, seasons: seasons), waiting: waiting, made: 0)
        else { return false }
        await bell
        return progress != nil && seasons != nil
    }

    /// Reads the screen again, all of it at once or not at all.
    ///
    /// A read that fails leaves the screen as it is (#413): what is on it is
    /// the best anybody has, and an error page in its place took away the
    /// very change the user had just made.
    ///
    /// - Parameter everything: also the title itself, with its offers.
    ///   Otherwise that only when the episodes may have moved the library
    ///   entry (#407): the server moves a series between Watchlist, Watching
    ///   and Watched as episodes are ticked, and adds it to the library with
    ///   its first mark (#487).
    private func readAgain(everything: Bool) async -> Bool {
        guard let before = said else { return false }
        // Before the queue is looked at: a change settled in between is then
        // kept, which costs nothing, rather than taken for known.
        let made = kept.count
        let waiting = await offline.waiting()
        var title = before.title
        if everything {
            guard let fresh = try? await client.title(titleId) else { return false }
            title = fresh
        }
        guard title.titleType == .tvSeries else {
            return await take(TitlePage(title: title), waiting: waiting, made: made)
        }
        async let readingSeasons = try? client.seasons(titleId: titleId)
        guard let progress = try? await client.progress(titleId: titleId),
              let seasons = await readingSeasons else { return false }
        if !everything, Self.entryMayHaveMoved(status: title.library?.status, progress: progress),
           let fresh = try? await client.title(titleId) {
            title = fresh
        }
        guard await take(TitlePage(title: title, progress: progress, seasons: seasons), waiting: waiting, made: made)
        else { return false }
        if everything { await refreshNotification() }
        return true
    }

    /// Takes over what the server said.
    ///
    /// - Parameters:
    ///   - waiting: what the queue held when it was asked. It may have been
    ///     sent meanwhile, too late for this answer or not: it is laid over
    ///     it, and the server asked once more.
    ///   - made: how many of `kept` had been settled when it was asked: the
    ///     answer knows those, unless they wait in the queue.
    /// - Returns: false if a newer read has taken over; nothing is changed.
    private func take(_ page: TitlePage, waiting: [PendingMutation], made: Int) async -> Bool {
        let still = await offline.waiting()
        guard !Task.isCancelled else { return false }
        // By what they say, not by id: the queue uses an id again once it
        // has been empty.
        let queued = page.changes(in: waiting + still.filter { !waiting.contains($0) })
        let here = page.changes(in: still)
        waits = !here.isEmpty
        if page.changes(in: waiting).contains(where: { !here.contains($0) }) { overtaken = true }
        said = page
        kept = queued + kept.dropFirst(made)
        show()
        // The sheet offers the episode after its own; the server decides
        // which one that is.
        if let logged = loggedEpisode {
            loggedEpisode?.next = nextOnSheet
            loggedEpisode?.milestone = milestone(after: logged.episodeId)
        }
        return true
    }

    private var nextOnSheet: LoggedEpisode.Next? {
        progress.flatMap { progress in
            progress.nextEpisodeCode.map { LoggedEpisode.Next(code: $0, name: progress.nextEpisodeName) }
        }
    }

    private func milestone(after episodeId: Int64) -> Milestone? {
        seasons.flatMap {
            Milestone.after(episodeId, in: $0.seasons, productionStatus: state.value?.productionStatus)
        }
    }

    /// Puts what is known on screen.
    private func show() {
        guard let page = said?.with(kept).with(underway) else { return }
        state = .content(page.title)
        progress = page.progress
        seasons = page.seasons
        adding = page.added ? (waits ? .waiting : .sending) : .no
        if selectedSeason == nil, let seasons {
            // Open the season holding the next episode, so the thing the user
            // came to do is already on screen.
            let next = progress?.nextEpisodeId
            selectedSeason = seasons.seasons
                .first { season in season.episodes.contains { $0.id == next } }?.seasonNumber
                ?? seasons.seasons.first { $0.seasonNumber > 0 }?.seasonNumber
        }
    }

    /// Makes a change: on screen with the tap, then on the server.
    ///
    /// Changes may overlap, so a run of episodes can be ticked as fast as
    /// somebody can tap (#414); ``OfflineClient`` sends them one at a time,
    /// in the order they were made.
    ///
    /// - Parameters:
    ///   - episode: the code of the episode it is about, for the message if
    ///     it is refused.
    ///   - owes: what to read once the server has it.
    ///   - retry: does the same again, if it is still to be done. Holds the
    ///     model, until the banner has gone: the refusal may arrive when the
    ///     screen has been left, and its Retry has to work all the same.
    private func make(
        _ change: TitleChange,
        owes: Read,
        episode: String? = nil,
        retry: @escaping @MainActor () async -> Void,
        write: @MainActor () async -> OfflineClient.Written
    ) async -> OfflineClient.Written {
        underway.append(change)
        show()
        let written = await write()
        // Unless the queue has been sent in the meantime.
        let still = written == .queued ? await offline.waiting() : []
        // The first, which is this one: they are settled in order.
        if let index = underway.firstIndex(of: change) { underway.remove(at: index) }
        if let choice = change.choice {
            if case .failed = written {} else { choices[choice, default: 0] += 1 }
        }
        switch written {
        case .sent:
            kept.append(change)
        case .queued:
            kept.append(change)
            waits = said.map { !$0.changes(in: still).isEmpty } ?? false
        case .failed(.unauthorised):
            // Signed out meanwhile: nothing to tell whoever comes next.
            break
        case .failed:
            let choice = change.choice
            let made = choice.flatMap { choices[$0] }
            undo?.refused(episode, of: awayTitle) { [self] in
                // Not over what the user has chosen instead meanwhile.
                guard choice.flatMap({ choices[$0] }) == made else { return }
                await retry()
            }
        }
        show()
        if case .failed = written {} else { untold = true }
        tellOthers()
        // After a refusal too: a server that failed half-way may have taken
        // the change all the same. Not for one that waits: it is read once
        // the queue has been sent.
        if written != .queued || !waits {
            read(owes)
        } else if owed != .nothing {
            read(owed)
        }
        return written
    }

    /// Tells the screens behind this one, once for a run of ticks: each time
    /// reloads Up Next and the Library.
    private func tellOthers() {
        guard untold, underway.isEmpty else { return }
        untold = false
        onChanged?()
    }

    /// Whether an episode is ticked, for a retry: the server may have taken
    /// the change it refused, and the user may have made it again by hand. A
    /// second mark would then be a second viewing.
    private func isTicked(_ id: Int64) -> Bool {
        guard seasons != nil else { return progress?.nextEpisodeId != id }
        return episode(id: id)?.watched ?? false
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
            // Nil, and no bell, while nothing could arrive.
            notifyNewEpisodes = Self.setting(for: titleId, in: settings)
        } catch {
            // As it was: still no switch, or the last position known.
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

    /// Mutes or un-mutes new-episode notifications for this series.
    func setNotifyNewEpisodes(_ on: Bool) async {
        let previous = notifyNewEpisodes
        notifyNewEpisodes = on
        do {
            let settings = try await client.setSeriesNotification(
                titleId: titleId, newEpisodes: on)
            notifyNewEpisodes = Self.setting(for: titleId, in: settings)
        } catch {
            // Put it back rather than leaving a switch that says something
            // the server does not, and say so: a switch that moves back by
            // itself looks broken.
            notifyNewEpisodes = previous
            guard error != .unauthorised else { return }
            undo?.refused(nil, of: awayTitle) { [self] in await setNotifyNewEpisodes(on) }
        }
    }

    /// One series' setting, defaulting to on when the server holds no row: it
    /// keeps one only for a series the user has turned off. Nil while no bell
    /// makes sense: the backend cannot reach iPhones, or notifications are off
    /// for the account.
    ///
    /// Shared by the read and the write so they cannot disagree about what
    /// an absent row means.
    static func setting(
        for titleId: Int64,
        in settings: NotificationSettingsResponse
    ) -> Bool? {
        guard settings.enabled, settings.reachesIPhone else { return nil }
        return settings.series.first { $0.titleId == titleId }?.newEpisodes ?? true
    }

    /// Toggles one episode's watched state.
    ///
    /// Unmarking matters more than it sounds: ticking the row below the one you
    /// meant is the most common mistake in a list of near-identical episodes.
    /// - Parameter offerCatchUp: false from the episode sheet, where the
    ///   banner would sit hidden behind it.
    func toggleEpisode(_ episode: EpisodeResponse, offerCatchUp: Bool = true) async {
        guard episode.aired else { return }
        catchUpOffer = nil
        let watched = !episode.watched
        // Counted before the write, from the list the user is looking at.
        let earlier = watched ? Self.earlierUnwatched(before: episode, in: seasons?.seasons ?? []) : 0
        if watched { marksMade += 1 }
        let before = statusNow
        let asked = statusesAsked
        let starts = startsTracking
        let written = await make(
            .episode(id: episode.id, watched: watched),
            owes: .watched,
            episode: episode.code,
            retry: { [self] in
                guard isTicked(episode.id) == episode.watched else { return }
                await toggleEpisode(episode, offerCatchUp: offerCatchUp)
            }
        ) {
            watched
                ? await offline.markEpisodeWatched(episodeId: episode.id, titleId: titleId, source: .details)
                : await offline.unmarkEpisode(episodeId: episode.id)
        }
        if case .failed = written { return }
        guard watched else {
            UsageAnalytics.log(.episodeUnwatched)
            return
        }
        offerUndo(
            UndoMessages.marked(episode.code, of: titleName), adding: starts && written == .sent,
            unmarking: [episode.id], backTo: before, asked: asked)
        if earlier > 0, offerCatchUp { catchUpOffer = CatchUpOffer(episode: episode, earlier: earlier) }
    }

    /// Marks everything up to and including one episode.
    ///
    /// What people reach for when logging a series they finished years ago.
    /// One request, idempotent on the server, so a mis-tap costs nothing.
    func markUpTo(_ episode: EpisodeResponse) async {
        guard episode.aired else { return }
        // Whatever gap the offer was about, this fills it or moves it.
        catchUpOffer = nil
        // What this will tick, read before the write, so an undo unticks
        // exactly these and leaves what was watched before alone.
        let ticking = Self.unwatchedUpTo(episode, in: seasons?.seasons ?? [])
        marksMade += 1
        let before = statusNow
        let asked = statusesAsked
        let starts = startsTracking
        let written = await make(
            .upTo(episodeId: episode.id),
            owes: .watched,
            retry: { [self] in await markUpTo(episode) }
        ) {
            await offline.markWatchedUpTo(episodeId: episode.id, titleId: titleId)
        }
        if case .failed = written { return }
        offerUndo(
            UndoMessages.marked(count: ticking.count, of: titleName), adding: starts && written == .sent,
            unmarking: ticking, backTo: before, asked: asked)
    }

    /// Marks every aired episode of one season, and no other season.
    ///
    /// For someone who watched a season elsewhere, or binged it before
    /// logging. Earlier seasons are left alone, but if they have gaps the
    /// same offer as after ticking one episode follows, counted from the
    /// season's first episode.
    func markSeason(_ season: SeasonResponse) async {
        guard Self.canMarkSeason(season) else { return }
        catchUpOffer = nil

        let first = season.episodes.filter(\.aired).min { $0.episodeNumber < $1.episodeNumber }
        let earlier = first.map { Self.earlierUnwatched(before: $0, in: seasons?.seasons ?? []) } ?? 0
        let ticking = season.episodes.filter { $0.aired && !$0.watched }
            .sorted { $0.episodeNumber < $1.episodeNumber }.map(\.id)
        marksMade += 1
        let before = statusNow
        let asked = statusesAsked
        let starts = startsTracking
        let written = await make(
            .season(season.seasonNumber),
            owes: .watched,
            retry: { [self] in await markSeason(season) }
        ) {
            await offline.markSeasonWatched(titleId: titleId, seasonNumber: season.seasonNumber)
        }
        if case .failed = written { return }
        offerUndo(
            UndoMessages.marked(count: ticking.count, of: titleName), adding: starts && written == .sent,
            unmarking: ticking, backTo: before, asked: asked)
        if let first, earlier > 0 { catchUpOffer = CatchUpOffer(episode: first, earlier: earlier) }
    }

    /// The series' name for an undo message, empty until it has loaded.
    private var titleName: String { state.value?.primaryTitle ?? "" }

    /// What the library entry says, before a change that may move it. A tick
    /// takes the series on, which the entry shows only once it has been read
    /// again: a second one made before that must not remember On hold.
    private var statusNow: LibraryEntry.Status? {
        guard let shown = state.value?.library?.status, shown != .completed else { return state.value?.library?.status }
        let last = (kept + underway).last { $0.ticks || $0.choice == .status }
        return last?.ticks == true ? .watching : shown
    }

    /// The banner that says the series is in the library now.
    private var addingOffer: UUID?

    /// Whether the next mark is what puts the series in the library: the
    /// server adds one that is not there with its first episode (#407), and
    /// the screen says so (#491). Not again for a second tick made before the
    /// entry of the first has been read.
    private var startsTracking: Bool {
        guard let title = state.value else { return false }
        return title.library == nil && adding == .no && !(kept + underway).contains(where: \.ticks)
    }

    /// How often a status has been chosen for this title, on any screen.
    private var statusesAsked: Int {
        state.value?.library.map { offline.statusChoices.count(of: $0.itemId) } ?? 0
    }

    /// Offers to untick episodes just ticked (#224), and to put the status
    /// back that the marks may have moved: a series on hold is Watching
    /// after one, and unticking alone leaves it there.
    ///
    /// Holds the model: only this screen knows whether another status has
    /// been chosen since, and the offer may outlive the screen.
    ///
    /// - Parameters:
    ///   - adding: the marks put the series in the library, which stays there
    ///     after an undo.
    ///   - ids: in the order they aired.
    ///   - before: what the library entry said.
    ///   - asked: how often a status had been asked for by then.
    ///   - then: runs once the undo has gone through.
    private func offerUndo(
        _ message: String,
        adding: Bool = false,
        unmarking ids: [Int64],
        backTo before: LibraryEntry.Status?,
        asked: Int,
        then: (@MainActor () -> Void)? = nil
    ) {
        guard !ids.isEmpty else { return }
        // The next of several quick ticks takes the banner's place before it
        // could be read, so it says so too. Not where the banner waits to be
        // closed: VoiceOver would hear it with every tick.
        let current = undo?.current
        let unread = current != nil && current?.id == addingOffer && current?.stays == false
        let adding = adding || unread
        defer { if adding { addingOffer = undo?.current?.id } }
        undo?.offer(adding ? UndoMessages.adding(message) : message) { [self] in
            // Not Watched, for a series that had new episodes: the server
            // takes that for all of them and would tick them again.
            let worked = await takeBack(
                ids, backTo: before == .completed ? nil : before, asked: asked, owes: .everything)
            if worked { then?() }
            return worked
        }
    }

    /// Takes a finished season back, all of it (#415): the way back from a
    /// series or a season marked by mistake once the undo has gone.
    ///
    /// The viewings go from the history with it, as when one episode is
    /// unticked, which is why the screen asks first.
    func unmarkSeason(_ season: SeasonResponse) async {
        catchUpOffer = nil
        let watched = season.episodes.filter(\.watched).sorted { $0.episodeNumber < $1.episodeNumber }
        await unmarkForGood(watched.map(\.id))
    }

    private func unmarkForGood(_ ids: [Int64]) async {
        _ = await takeBack(ids, owes: .everything, counted: true) { [self] left in
            undo?.refused(nil, of: awayTitle) { [self] in await unmarkForGood(left) }
        }
    }

    /// Unticks several episodes, and puts a status back: all on screen at
    /// once, and one change on its way to the server, so that what is tapped
    /// next comes after all of it. The first refusal ends it.
    ///
    /// - Parameters:
    ///   - ids: in the order they aired. Taken back from the last one, so
    ///     that what comes next is guessed right.
    ///   - status: not put back over one asked for since; `asked` says.
    ///   - counted: false for an undo, which takes back a mark rather than
    ///     unwatching.
    ///   - refused: told which episodes were not done, unless it was for
    ///     being signed out: there is nobody to tell then.
    /// - Returns: whether all of it went through.
    private func takeBack(
        _ ids: [Int64],
        backTo status: LibraryEntry.Status? = nil,
        asked: Int = 0,
        owes: Read,
        counted: Bool = false,
        refused: ((_ left: [Int64]) -> Void)? = nil
    ) async -> Bool {
        // Without an entry there is no status left to put back.
        var back: (itemId: Int64, status: UpdateWatchlistItem.Status)?
        if let status, asked == statusesAsked, let entry = state.value?.library,
           // One this build does not know cannot be sent (#438).
           let old = UpdateWatchlistItem.Status(rawValue: status.rawValue), old != .unknownDefaultOpenApi {
            back = (entry.itemId, old)
        }
        var changes = ids.reversed().map { TitleChange.episode(id: $0, watched: false) }
        if back != nil, let status { changes.append(.status(status)) }
        guard !changes.isEmpty else { return true }
        underway += changes
        show()
        let outcome = await offline.takeBack(ids.reversed(), undo: !counted, status: back)
        for change in changes {
            if let index = underway.firstIndex(of: change) { underway.remove(at: index) }
        }
        if outcome.done > 0 {
            kept += changes.prefix(outcome.done)
            untold = true
            if counted { UsageAnalytics.log(.episodeUnwatched) }
        }
        if case .failed(let failure) = outcome.written, failure != .unauthorised {
            refused?(Array(ids.dropLast(outcome.done)))
        }
        let still = await offline.waiting()
        waits = said.map { !$0.changes(in: still).isEmpty } ?? false
        show()
        tellOthers()
        if !waits {
            read(owes)
        } else if owed != .nothing {
            read(owed)
        }
        return outcome.done == changes.count
    }

    /// How many episodes "Watched" for the whole series would tick (#415).
    /// None for a film, and nil while neither the episodes nor the count of
    /// a series has been read.
    var episodesLeft: Int? {
        guard state.value?.titleType == .tvSeries else { return 0 }
        guard let seasons else { return progress.map { max($0.airedEpisodes - $0.watchedEpisodes, 0) } }
        return Self.unwatchedMainRun(seasons.seasons).count
    }

    /// The aired episodes of the series proper that are not watched, in order.
    nonisolated static func unwatchedMainRun(_ seasons: [SeasonResponse]) -> [Int64] {
        seasons.flatMap(\.episodes)
            .filter { $0.seasonNumber > 0 && $0.aired && !$0.watched }
            .sorted { ($0.seasonNumber, $0.episodeNumber) < ($1.seasonNumber, $1.episodeNumber) }
            .map(\.id)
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
            onChanged?()
            // The server moved the library entry to Watched with this
            // viewing; re-read it so the status row says so now, not on the
            // next visit.
            await load()
        case .queued: filmLog = .queued(day)
        case .failed(let failure): filmLog = .failed(failure)
        }
    }

    /// Adds this title to the library.
    ///
    /// Says so at once, and reads the entry afterwards rather than guessing
    /// it: the server assigns the item id everything else on this screen
    /// writes to, and inventing one locally would give the rating control
    /// something to change that does not exist.
    func addToLibrary(_ title: TitleResponse) async {
        // Added already, and the button has not gone yet.
        guard adding == .no, state.value?.library == nil else { return }
        let request = AddToWatchlist(
            providerId: title.providerId,
            titleType: AddToWatchlist.TitleType(rawValue: title.titleType.rawValue) ?? .movie
        )
        let written = await make(
            .added,
            owes: .everything,
            retry: { [self] in await addToLibrary(title) }
        ) {
            await offline.addToLibrary(request, source: .details)
        }
        if case .failed = written { return }
    }

    /// For a series, Watched ticks every aired episode with it (#168): the
    /// screen asks first, and an undo follows that puts back both (#415).
    func setStatus(itemId: Int64, status: UpdateWatchlistItem.Status) async {
        guard let shown = LibraryEntry.Status(rawValue: status.rawValue) else { return }
        // This answers what was offered before.
        catchUpOffer = nil
        let before = statusNow
        let ticking = status == .completed ? Self.unwatchedMainRun(seasons?.seasons ?? []) : []
        if !ticking.isEmpty { marksMade += 1 }
        await updateEntry(
            itemId: itemId, UpdateWatchlistItem(status: status), showing: .status(shown)
        ) { [self] asked, _ in
            offerUndo(
                UndoMessages.marked(count: ticking.count, of: titleName),
                unmarking: ticking, backTo: before, asked: asked)
        }
    }

    /// Records what the user thought of it, out of ten.
    ///
    /// Ten because that is the scale the column has held since the first
    /// migration, and the one the TMDB and IMDb figures beside it are on;
    /// ``RatingBlock`` shows it as five stars in halves.
    ///
    /// - Parameter rating: 1 to 10, or nil to remove the rating.
    func setRating(itemId: Int64, rating: Int?) async {
        filmRatedHigh = nil
        let thisOne = UUID()
        newestRating = thisOne
        await updateEntry(itemId: itemId, Self.ratingUpdate(rating), showing: .rating(rating)) { [self] _, written in
            // Not for a rating corrected meanwhile, nor for one that waits for
            // a connection, where nothing could be shown.
            guard newestRating == thisOne, written == .sent else { return }
            if state.value?.titleType == .movie, let rating, rating >= ReviewPrompt.happyRating {
                filmRatedHigh = UUID()
            }
        }
    }

    /// Asked, or left it: one rating is one moment, also when the screen
    /// comes back. - Parameter moment: not one that has begun since.
    func filmRatedHighSeen(_ moment: UUID) {
        if filmRatedHigh == moment { filmRatedHigh = nil }
    }

    /// Nil becomes `clearRating` rather than a nil rating: the generated client
    /// drops nil fields, and the server reads a missing rating as "unchanged".
    nonisolated static func ratingUpdate(_ rating: Int?) -> UpdateWatchlistItem {
        guard let rating else { return UpdateWatchlistItem(clearRating: true) }
        return UpdateWatchlistItem(rating: Double(rating))
    }

    func removeFromLibrary(itemId: Int64) async {
        // Removed already, and the button has not gone yet.
        guard let shown = state.value, let entry = shown.library else { return }
        _ = await make(
            .removed,
            owes: .everything,
            retry: { [self] in await removeFromLibrary(itemId: itemId) }
        ) {
            await offline.removeFromLibrary(
                itemId: itemId,
                mediaType: UsageAnalytics.MediaType(raw: shown.titleType.rawValue),
                wasOnWatchlist: entry.status == .watchlist
            )
        }
    }

    /// - Parameter then: runs once the change is in, also after a retry, and
    ///   is told how often a status had been asked for, this time included.
    private func updateEntry(
        itemId: Int64,
        _ update: UpdateWatchlistItem,
        showing change: TitleChange,
        then: @escaping @MainActor (_ asked: Int, _ written: OfflineClient.Written) -> Void = { _, _ in }
    ) async {
        // This one included.
        let asked = offline.statusChoices.count(of: itemId) + 1
        let type = state.value.map { UsageAnalytics.MediaType(raw: $0.titleType.rawValue) }
        let written = await make(
            change,
            owes: .everything,
            retry: { [self] in await updateEntry(itemId: itemId, update, showing: change, then: then) }
        ) {
            await offline.updateLibraryItem(itemId: itemId, update, mediaType: type, source: .details)
        }
        if case .failed = written { return }
        then(asked, written)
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

    /// Records the next unwatched episode as watched.
    ///
    /// This is the interaction the product is judged on, so it has to feel
    /// certain: the count and the button move on with the tap, and the sheet
    /// opens as soon as the mark is in. Progress is read again afterwards,
    /// because the server owns what "next" means.
    func markNextEpisodeWatched() async {
        guard let progress, let next = progress.nextEpisodeId else { return }
        // Read before the mark: with it progress moves on to the episode
        // after this one.
        await logEpisode(next, code: progress.nextEpisodeCode, name: progress.nextEpisodeName)
    }

    private func logEpisode(_ next: Int64, code: String?, name: String?) async {
        guard !isMarking else { return }
        catchUpOffer = nil

        // Busy until the mark is in: a double tap would log two episodes.
        // The rating on the sheet has its own busy state, so it answers
        // throughout.
        isMarking = true
        marksMade += 1
        let before = statusNow
        let asked = statusesAsked
        let starts = startsTracking
        let written = await make(
            .episode(id: next, watched: true),
            owes: .watched,
            episode: code,
            // This episode, not whichever is next by then.
            retry: { [self] in
                guard !isTicked(next) else { return }
                await logEpisode(next, code: code, name: name)
            }
        ) {
            await offline.markEpisodeWatched(episodeId: next, titleId: titleId, source: .details)
        }
        isMarking = false
        if case .failed = written { return }
        if let code {
            // Undoing closes the log sheet for this episode: a rating or note
            // saved afterwards would describe a viewing that no longer exists.
            offerUndo(
                UndoMessages.marked(code, of: titleName), adding: starts && written == .sent,
                unmarking: [next], backTo: before, asked: asked
            ) { [self] in
                if loggedEpisode?.episodeId == next { loggedEpisode = nil }
            }
        }

        // The sheet holds its own copy of the title's name; from the sheet's
        // last copy when one is open.
        let previous = loggedEpisode
        loggedEpisode = LoggedEpisode(
            episodeId: next,
            code: code,
            name: name,
            titleName: previous?.titleName ?? titleName,
            watchedAt: .now,
            queued: written == .queued,
            next: nextOnSheet,
            milestone: milestone(after: next),
            // Kept until the new figure arrives, so the line does not blink.
            streak: previous?.streak)
        // What was said about the episode before this one goes to the server
        // in the background: Next must not wait on it.
        if let previous { saveReview(previous) }

        guard written == .sent else { return }
        if let streak = await streak() { loggedEpisode?.streak = streak }
    }

    /// Whether reviews are being sent; one write at a time.
    private var isSendingReviews = false
    /// Whether every sheet that closed has been dealt with, for tests.
    var reviewsSent: Bool { !isSendingReviews && closedReviews.isEmpty }
    /// Sheets that closed or moved on with a review the server may not have.
    private var closedReviews: [LoggedEpisode] = []
    /// The open sheet's write under way. Only a sheet can show that it
    /// failed, so it has no queue behind it.
    private var openWrite: Task<Bool, Never>?
    /// How long a closed sheet waits for that write before giving it up: on a
    /// connection that stalls, what the sheet held would otherwise be in
    /// memory alone for a minute.
    private static let openWritePatience: Duration = .seconds(3)

    /// Sends what a sheet says about its episode: rating, mood and note,
    /// replaced together on the latest viewing of it. Returns at once.
    ///
    /// For the open sheet, what is sent is whatever it says when the write
    /// goes out, and the loop goes round again until the server has the
    /// latest, so a quick change and change back cannot leave the first on
    /// the server. A sheet that has closed is sent from its last snapshot, and
    /// kept when there is no connection (#439). Writes go one at a time, in
    /// order; repeating a write is harmless.
    func saveReview(_ logged: LoggedEpisode) {
        if loggedEpisode?.isSameViewing(as: logged) != true {
            closedReviews.append(logged)
            if let openWrite {
                Task {
                    try? await Task.sleep(for: Self.openWritePatience)
                    openWrite.cancel()
                }
            }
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
            let body = review.asSent
            if closed {
                let written = await offline.reviewEpisode(episodeId: target.episodeId, body)
                closedReviews.removeFirst()
                switch written {
                case .sent, .queued: break
                // The viewing was taken back, and this with it.
                case .failed(.notFound): break
                // Its user signed out: nothing of theirs is for the next one.
                case .failed(.unauthorised): closedReviews.removeAll()
                case .failed: undo?.refused(target.code, of: awayTitle) { [self] in saveReview(target) }
                }
                continue
            }
            let write = Task { [client] in
                (try? await client.reviewEpisodeWatch(episodeId: target.episodeId, body)) != nil
            }
            openWrite = write
            let saved = await write.value
            openWrite = nil
            if loggedEpisode?.isSameViewing(as: target) == true {
                if saved {
                    loggedEpisode?.savedReview = review
                    loggedEpisode?.reviewFailed = false
                } else {
                    loggedEpisode?.reviewFailed = true
                    // The sheet offers to try again; one that closed meanwhile
                    // has nobody to.
                    if closedReviews.isEmpty { return }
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
}

extension TitleDetailModel {

    /// Whether the title is on its way into the library.
    enum Adding: Equatable {
        case no
        /// With the server; its entry is a moment away.
        case sending
        /// Kept on the device until there is a connection.
        case waiting
    }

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

            var asSent: ReviewWatch { ReviewWatch(mood: mood, note: trimmedNote, rating: rating) }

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
        /// The season or series this episode completed (#482).
        var milestone: Milestone?
        var streak: Streak?

        func isSameViewing(as other: LoggedEpisode) -> Bool {
            episodeId == other.episodeId && watchedAt == other.watchedAt
        }

        /// Constant, so "Next" updates the open sheet instead of closing it
        /// and opening another.
        var id: String { "log" }
    }
}
