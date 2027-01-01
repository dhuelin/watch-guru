import Foundation
import WatchGuruAPI
import WidgetKit

/// The client, with the train journey accounted for (#14).
///
/// Wraps ``WatchGuruClient`` rather than living inside it, so the network layer
/// stays a thin mapping of one call to one result and the decisions about what
/// to cache and what to queue are visible in one place.
///
/// Two behaviours, and they are not symmetric:
///
/// - **Reads** go to the network first and fall back to the last snapshot.
///   Never the other way round: showing a stale library to someone with a
///   working connection would be a bug.
/// - **Writes** go to the network first and fall back to the queue, and the
///   caller is told it worked. That is the point — marking an episode on a
///   train has to feel like it worked, because it did.
///
/// And one rule over both (#412): **changes reach the server in the order
/// they were made.** One change is sent at a time, and never past one that
/// still waits: while anything waits, a new change joins the queue behind it
/// and the queue is sent in order. A status set once the signal is back would
/// otherwise be undone by the older one from the tunnel, replayed after it.
actor OfflineClient {

    /// What happened to a change the user made.
    enum Written: Equatable, Sendable {
        /// The server has it.
        case sent
        /// Stored locally; it will be sent when there is a network.
        case queued
        /// The server refused it, and the user needs to know.
        case failed(APIFailure)

        /// What a change made by someone who has since signed out comes to.
        fileprivate static let signedOut = Written.failed(.unauthorised)
    }

    /// How long a change waits for the server's answer before it is queued
    /// instead, by default.
    static let patience: Duration = .seconds(15)

    private let client: WatchGuruClient
    private let cache: SnapshotCache
    private let queue: MutationQueue

    /// What the home-screen widget reads.
    ///
    /// Written from here rather than from a screen, because the widget has to be
    /// right whether the user opened Home, came back from the background, or
    /// marked something from the widget itself — and this is the one place all
    /// three pass through.
    private let feed: WidgetFeedStore
    /// What the Coming up widget reads (#281), written alongside Up Next.
    private let comingUpFeed: ComingUpFeedStore
    /// Posters and stills, shrunk for the widgets (#281).
    private let artwork: WidgetArtwork
    /// When the Coming up feed was last fetched, so opening Home ten times an
    /// hour does not mean ten calendar requests.
    private var comingUpFetchedAt: Date?
    /// Bumped on sign-out. Work that awaited the network checks it before
    /// writing, so a fetch that outlives a sign-out cannot put the previous
    /// user's calendar or posters back in the App Group.
    private var generation = 0
    /// Marks the server took a moment ago, which a list in hand may not know
    /// of (#412).
    private var recent = RecentMarks()
    /// How long a change waits for an answer; see ``patient(_:)``.
    private let patience: Duration
    /// Told of each viewing the user recorded, sent or queued (#430).
    private let onViewing: @Sendable () -> Void

    init(
        client: WatchGuruClient,
        cache: SnapshotCache,
        queue: MutationQueue,
        feed: WidgetFeedStore = WidgetFeedStore(),
        comingUpFeed: ComingUpFeedStore = ComingUpFeedStore(),
        artwork: WidgetArtwork = WidgetArtwork(),
        patience: Duration = OfflineClient.patience,
        onViewing: @escaping @Sendable () -> Void = {}
    ) {
        self.client = client
        self.cache = cache
        self.queue = queue
        self.feed = feed
        self.comingUpFeed = comingUpFeed
        self.artwork = artwork
        self.patience = patience
        self.onViewing = onViewing
    }

    // MARK: - Reads

    /// The server's largest page of the library, and how many of them are
    /// read: 5,000 titles, well past any import seen so far.
    private static let libraryPageSize = 100
    private static let libraryMaxPages = 50

    /// The whole library, from the network when possible.
    ///
    /// Every page, not only the first (#400): the Library searches, sorts and
    /// filters what it holds, so a title on a later page would look lost. A
    /// page that fails fails the read; half a library is not shown as all of
    /// it.
    ///
    /// A cached answer is returned only when offline. An upstream error means
    /// the backend is up and answering, so its answer — including an empty one
    /// — is the truth; substituting a snapshot there would hide a real state.
    func library(
        status: WatchlistControllerAPI.Status_listWatchlist? = nil
    ) async throws(APIFailure) -> [WatchlistItemResponse] {
        try await libraryRead(status: status).rows
    }

    /// ``library(status:)``, and whether it is only the copy from last time.
    func libraryRead(
        status: WatchlistControllerAPI.Status_listWatchlist? = nil
    ) async throws(APIFailure) -> ListRead<WatchlistItemResponse> {
        // Read before the list as well: a change sent while the pages were on
        // their way is in the queue no more, and perhaps not in the list.
        let waiting = queue.pending()
        let known = libraryChanges.count
        libraryReads += 1
        defer {
            libraryReads -= 1
            if libraryReads == 0 { libraryChanges = [] }
        }
        do {
            let started = generation
            // Locals, so the closure below takes nothing of the actor with it.
            let client = client
            let size = Self.libraryPageSize
            let read = try await PagedRows<WatchlistItemResponse>.readAll(
                pageSize: size, maxPages: Self.libraryMaxPages, id: { $0.id }
            ) { (page: Int) async throws(APIFailure) -> [WatchlistItemResponse] in
                try await client.library(status: status, page: page, size: size)
            }
            // Signed out while this was in flight: hand it back, keep nothing.
            guard generation == started else { return ListRead(rows: read, isKeptCopy: false) }
            serverAnswered()
            // A change the server took while the pages were on their way may
            // not be in them.
            let items = Self.changed(read, by: Array(libraryChanges.dropFirst(known)))
            // Only the unfiltered list is cached: it is what the app opens on,
            // and caching every filter would store overlapping copies of the
            // same rows.
            if status == nil { cache.put(SnapshotCache.Key.library, items) }
            return ListRead(rows: withWaiting(items, before: waiting, status: status), isKeptCopy: false)
        } catch {
            if case .offline = error, status == nil, let kept = keptLibrary(before: waiting) {
                return ListRead(rows: kept, isKeptCopy: true)
            }
            throw error
        }
    }

    /// How many reads of the library are under way, and the changes to it the
    /// server has taken since the first of them began (#439).
    private var libraryReads = 0
    private var libraryChanges: [PendingMutation] = []

    /// The whole library as it was last seen, with the changes that wait in
    /// it; nil when there is no copy.
    func keptLibrary() -> [WatchlistItemResponse]? {
        keptLibrary(before: queue.pending())
    }

    private func keptLibrary(before: [PendingMutation]) -> [WatchlistItemResponse]? {
        guard let cached: SnapshotCache.Cached<[WatchlistItemResponse]> = cache.get(SnapshotCache.Key.library)
        else { return nil }
        return withWaiting(cached.value, before: before, status: nil)
    }

    /// The library with the changes that wait already in it (#413): without
    /// them a title removed on the train was back on the next visit to the
    /// Library, and a status set there had gone back.
    ///
    /// Only what the user changed about an entry. How far they are through a
    /// series is counted by the server and follows once it has the marks.
    private func withWaiting(
        _ items: [WatchlistItemResponse],
        before: [PendingMutation],
        status filter: WatchlistControllerAPI.Status_listWatchlist?
    ) -> [WatchlistItemResponse] {
        let waiting = before + queue.pending().filter { !before.contains($0) }
        return Self.changed(items, by: waiting).filter { filter == nil || filter?.rawValue == $0.status.rawValue }
    }

    /// The library with these changes made to it.
    private static func changed(
        _ items: [WatchlistItemResponse], by changes: [PendingMutation]
    ) -> [WatchlistItemResponse] {
        if changes.isEmpty { return items }
        var removed: Set<Int64> = []
        var updates: [Int64: [UpdateWatchlistItem]] = [:]
        for mutation in changes {
            switch mutation {
            case .removeFromLibrary(_, let itemId):
                removed.insert(itemId)
            case .updateLibraryItem(_, let itemId, let status, let rating, let clearRating):
                updates[itemId, default: []].append(UpdateWatchlistItem(
                    clearRating: clearRating,
                    rating: rating,
                    status: status.flatMap(UpdateWatchlistItem.Status.init(rawValue:))
                ))
            default:
                break
            }
        }
        return items.compactMap { item in
            guard !removed.contains(item.id) else { return nil }
            var shown = item
            for update in updates[item.id] ?? [] {
                if let status = update.status.flatMap({ WatchlistItemResponse.Status(rawValue: $0.rawValue) }) {
                    shown.status = status
                }
                if update.clearRating == true {
                    shown.userRating = nil
                } else if let rating = update.rating {
                    shown.userRating = rating
                }
            }
            return shown
        }
    }

    func upNext(limit: Int = WatchGuruClient.upNextLimit) async throws(APIFailure) -> [UpNextResponse] {
        try await upNextRead(limit: limit).rows
    }

    /// ``upNext(limit:)``, and whether it is only the copy from last time.
    func upNextRead(
        limit: Int = WatchGuruClient.upNextLimit
    ) async throws(APIFailure) -> ListRead<UpNextResponse> {
        do {
            let started = generation
            let asked = recent.moment
            let entries = try await client.upNext(limit: limit)
            // Signed out while this was in flight: hand it back, keep nothing.
            guard generation == started else { return ListRead(rows: entries, isKeptCopy: false) }
            serverAnswered()
            // A mark the server took while this list was on its way may not
            // be in it: the list was perhaps made first.
            let current = recent.without(
                since: asked, entries, titleId: { $0.titleId }, episodeId: { $0.nextEpisodeId })
            cache.put(SnapshotCache.Key.upNext, current)
            let shown = withoutWaiting(current)
            publishToWidget(shown)
            // Not awaited: Home shows Up Next now, and the calendar for the
            // widget follows in the background.
            Task { await refreshComingUpWidget() }
            return ListRead(rows: shown, isKeptCopy: false)
        } catch {
            if case .offline = error, let kept = keptUpNext() { return ListRead(rows: kept, isKeptCopy: true) }
            throw error
        }
    }

    /// Up Next as it was last seen, less what a waiting mark has dealt with;
    /// nil when there is no copy.
    func keptUpNext() -> [UpNextResponse]? {
        guard let cached: SnapshotCache.Cached<[UpNextResponse]> = cache.get(SnapshotCache.Key.upNext)
        else { return nil }
        return withoutWaiting(cached.value)
    }

    /// Up Next without what a waiting mark has dealt with (#412).
    ///
    /// The server does not know about those marks yet, and the last snapshot
    /// is older still, so both go on offering an episode the user has already
    /// marked. Tapping it again was how a tunnel turned into rewatches. For a
    /// mark of one episode that is the card offering that episode; for a
    /// catch-up or a whole season it is the series' card whatever it offers,
    /// since the episode it shows is nearly always one the mark covers. Which
    /// episode comes next only the server can say, so the card goes and comes
    /// back with the next episode once the mark has been sent.
    private func withoutWaiting(_ entries: [UpNextResponse]) -> [UpNextResponse] {
        let pending = queue.pending()
        let waiting = pending.compactMap(\.watched)
        let gone = Self.offUpNext(pending)
        if waiting.isEmpty, gone.isEmpty { return entries }
        return entries.filter { card in
            !waiting.contains { $0.covers(titleId: card.titleId, episodeId: card.nextEpisodeId) }
                && !gone.contains(card.libraryItemId)
        }
    }

    /// The library entries these changes leave without a place on Up Next:
    /// taken out, or with a status other than Watching (#458). The last
    /// change to an entry counts, since an Undo puts it back.
    private static func offUpNext(_ changes: [PendingMutation]) -> Set<Int64?> {
        var gone: Set<Int64?> = []
        for change in changes {
            switch change {
            case .updateLibraryItem(_, let itemId, let status?, _, _):
                if status == UpdateWatchlistItem.Status.watching.rawValue {
                    gone.remove(itemId)
                } else {
                    gone.insert(itemId)
                }
            case .removeFromLibrary(_, let itemId):
                gone.insert(itemId)
            default:
                break
            }
        }
        return gone
    }

    /// The server has taken a change, sent just now or from the queue.
    ///
    /// For a mark, the lists made before it are now wrong about that series:
    /// the one kept for a day without signal is corrected, and one still on
    /// its way is corrected when it arrives. A title taken out or changed is
    /// so in the kept library too, or it would be back the next time that is
    /// shown (#439).
    private func accepted(_ mutation: PendingMutation) {
        switch mutation {
        case .removeFromLibrary, .updateLibraryItem:
            if libraryReads > 0 { libraryChanges.append(mutation) }
            cache.amend(SnapshotCache.Key.library, as: [WatchlistItemResponse].self) {
                Self.changed($0, by: [mutation])
            }
            let gone = Self.offUpNext([mutation])
            if !gone.isEmpty {
                cache.amend(SnapshotCache.Key.upNext, as: [UpNextResponse].self) { cards in
                    cards.filter { !gone.contains($0.libraryItemId) }
                }
            }
        default:
            break
        }
        guard let watched = mutation.watched else { return }
        let viewing = mutation.episodeMark.flatMap { mark in
            mark.clientRef.map { RecentMarks.Viewing(clientRef: $0, watchedAt: mark.watchedAt) }
        }
        recent.accepted(watched, viewing: viewing)
        cache.amend(SnapshotCache.Key.upNext, as: [UpNextResponse].self) { cards in
            cards.filter { !watched.covers(titleId: $0.titleId, episodeId: $0.nextEpisodeId) }
        }
    }

    // MARK: - Writes

    /// - Parameter source: where the mark was made, for analytics.
    func markEpisodeWatched(
        episodeId: Int64, titleId: Int64, source: UsageAnalytics.EpisodeSource
    ) async -> Written {
        let client = client
        // Its reference and time are given to both closures when the change
        // is sent or queued, not now: by then this may have waited its turn
        // behind the very mark it repeats. An episode the server took a
        // moment ago, tapped again on a card that still offered it, is that
        // same viewing and is sent under its reference, so the server
        // answers with the viewing it has (#412). A mark that still waits is
        // handled by the queue, which keeps the first.
        let written = await write(episode: episodeId) { viewing in
            _ = try await client.markEpisodeWatched(
                episodeId: episodeId, watchedAt: viewing.watchedAt, clientRef: viewing.clientRef)
        } queueing: { id, viewing in
            .markEpisodeWatched(
                id: id, episodeId: episodeId, titleId: titleId,
                watchedAt: viewing.watchedAt, clientRef: viewing.clientRef)
        }
        // Sent and queued both mean the user is done with this episode. A
        // refusal does not: the episode really is still next, and advancing the
        // home screen would hide that.
        switch written {
        case .sent, .queued: advanceWidget(past: episodeId)
        case .failed: break
        }
        return viewing(written, .episodeWatched(source))
    }

    /// Logs a film, on the date the user says they watched it.
    ///
    /// Queued like everything else, which is why the reference matters more
    /// here than anywhere: a film log is not idempotent server-side — a second
    /// one is a rewatch — so without it a reply lost on a train would become a
    /// film the user watched twice.
    func logFilmWatched(titleId: Int64, watchedAt: Date) async -> Written {
        let client = client
        let clientRef = Self.newClientRef()
        let written = await write {
            _ = try await client.logFilmWatched(
                titleId: titleId, watchedAt: watchedAt, clientRef: clientRef)
        } queueing: { id in
            .logFilmWatched(id: id, titleId: titleId, watchedAt: watchedAt, clientRef: clientRef)
        }
        return viewing(written, .filmWatched)
    }

    /// Unticks episodes for an undo (#224).
    ///
    /// In order like every change: what waits in the queue is sent first, so
    /// an unmark never lands ahead of the mark it takes back; if the queue
    /// cannot be sent, the unmarks wait behind it.
    ///
    /// - Returns: false if the server refused any of them.
    func unmark(_ episodeIds: [Int64]) async -> Bool {
        await takeBack(episodeIds, undo: true).done == episodeIds.count
    }

    /// How often a status has been chosen for each library entry, or it was
    /// removed, on any screen. An undo that puts a status back does not go
    /// over one chosen since (#415). Readable without waiting, so that a tick
    /// shows with the tap.
    nonisolated let statusChoices = StatusChoices()

    /// How several changes made as one went.
    struct Together: Equatable, Sendable {
        /// How many of them the server has or the queue holds, from the
        /// first on.
        let done: Int
        let written: Written
    }

    /// Several episodes unticked, and perhaps a status put back: one change
    /// to whoever makes it (#415), and one turn here. Sent one by one, each
    /// with a turn of its own, a tap made meanwhile slipped in between and
    /// the rest then went over it.
    ///
    /// Once the connection goes, what is left waits in the queue together.
    /// The first refusal ends it.
    ///
    /// - Parameters:
    ///   - episodeIds: in the order they are sent.
    ///   - undo: whether this takes back marks made a moment ago, rather
    ///     than saying that the episodes were not watched.
    ///   - status: the library entry and what it goes back to, sent last.
    func takeBack(
        _ episodeIds: [Int64],
        undo: Bool,
        status: (itemId: Int64, status: UpdateWatchlistItem.Status)? = nil
    ) async -> Together {
        var steps: [@Sendable (Int64) -> PendingMutation] = episodeIds.map { episode -> @Sendable (Int64) -> PendingMutation in
            { id in .unmarkEpisode(id: id, episodeId: episode, undo: undo ? true : nil) }
        }
        if let status {
            steps.append { id in
                .updateLibraryItem(
                    id: id, itemId: status.itemId, status: status.status.rawValue, rating: nil, clearRating: nil)
            }
        }
        guard !steps.isEmpty else { return Together(done: 0, written: .sent) }
        // Whatever comes of it, these viewings are none, as in `unmarkEpisode`.
        for episode in episodeIds { recent.forget(episodeId: episode) }
        let user = generation
        let all = steps
        // Not cancelled with its caller, like every write.
        return await Task { await together(all, by: user) }.value
    }

    private func together(_ steps: [@Sendable (Int64) -> PendingMutation], by user: Int) async -> Together {
        if let kept = joined(steps, by: user) { return kept }
        let finished = await leaving?()
        defer { finished?() }
        await enter()
        defer { leave() }
        // Whoever had the turn left something behind, as in `written`.
        if let kept = joined(steps, by: user) { return kept }
        for (done, step) in steps.enumerated() {
            guard generation == user else { return Together(done: done, written: .signedOut) }
            let mutation = step(0)
            let failure = await patient { [self] in await replay(mutation) }
            guard generation == user else { return Together(done: done, written: .signedOut) }
            if Self.arrived(failure) {
                accepted(mutation)
            } else if let failure, failure.unanswered {
                // Just tried, so no run is asked for.
                for left in steps[done...] { queue.enqueue(left) }
                onQueued?(queue.pending().count)
                return Together(done: steps.count, written: .queued)
            } else if let failure {
                return Together(done: done, written: .failed(failure))
            }
        }
        return Together(done: steps.count, written: .sent)
    }

    /// All of them behind those that wait, when any do.
    private func joined(_ steps: [@Sendable (Int64) -> PendingMutation], by user: Int) -> Together? {
        guard generation == user else { return Together(done: 0, written: .signedOut) }
        guard let first = steps.first, queue.enqueueBehindWaiting(first) != nil else { return nil }
        for step in steps.dropFirst() { queue.enqueue(step) }
        onQueued?(queue.pending().count)
        kick()
        return Together(done: steps.count, written: .queued)
    }

    func unmarkEpisode(episodeId: Int64) async -> Written {
        // Whatever comes of it, the user has said this viewing is not one:
        // the next mark of the episode is a new viewing.
        recent.forget(episodeId: episodeId)
        let client = client
        return await write {
            try await client.unmarkEpisode(episodeId: episodeId)
        } queueing: { id in
            .unmarkEpisode(id: id, episodeId: episodeId)
        }
    }

    /// What a log sheet still held when it closed (#439): a rating, a mood and
    /// a note on the latest viewing of the episode. Kept like any other change
    /// when it cannot be sent, since the sheet is no longer there to say so.
    func reviewEpisode(episodeId: Int64, _ review: ReviewWatch) async -> Written {
        let client = client
        return await write {
            _ = try await client.reviewEpisodeWatch(episodeId: episodeId, review)
        } queueing: { id in
            .reviewEpisode(
                id: id, episodeId: episodeId, rating: review.rating, mood: review.mood?.rawValue, note: review.note)
        }
    }

    /// - Parameter titleId: the series, so Up Next can leave it out while
    ///   this waits.
    func markWatchedUpTo(episodeId: Int64, titleId: Int64) async -> Written {
        let client = client
        let markedAt = Date.now
        let written = await write {
            _ = try await client.markWatchedUpTo(episodeId: episodeId, watchedAt: markedAt)
        } queueing: { id in
            .markWatchedUpTo(id: id, episodeId: episodeId, titleId: titleId, watchedAt: markedAt)
        }
        leaveOutOfWidget(titleId, after: written)
        return viewing(written, .episodesCaughtUp)
    }

    func markSeasonWatched(titleId: Int64, seasonNumber: Int) async -> Written {
        let client = client
        let markedAt = Date.now
        let written = await write {
            _ = try await client.markSeasonWatched(
                titleId: titleId, seasonNumber: seasonNumber, watchedAt: markedAt)
        } queueing: { id in
            .markSeasonWatched(id: id, titleId: titleId, seasonNumber: seasonNumber, watchedAt: markedAt)
        }
        leaveOutOfWidget(titleId, after: written)
        return viewing(written, .seasonWatched)
    }

    /// - Parameter forceStatus: make the requested status win over an entry
    ///   already in the library (a quick status, #159). Off for a plain add,
    ///   which leaves an existing entry as the server has it.
    /// - Parameter source: where the add was made, for analytics.
    func addToLibrary(
        _ request: AddToWatchlist, forceStatus: Bool = false, source: UsageAnalytics.AddSource
    ) async -> Written {
        // A kind this build does not know (#438): the server would refuse
        // it, now or from the queue.
        guard request.titleType != .unknownDefaultOpenApi else {
            return .failed(.unexpected(status: nil, message: "unknown title type")) // not copy
        }
        // The library changed, so the Coming up widget refetches at the next
        // chance rather than up to an hour later (#281).
        comingUpFetchedAt = nil
        let written = await write { [self] in
            try await add(request, forceStatus: forceStatus)
        } queueing: { id in
            .addToLibrary(
                id: id,
                providerId: request.providerId,
                titleType: request.titleType.rawValue,
                status: request.status?.rawValue,
                forceStatus: forceStatus ? true : nil
            )
        }
        let type = UsageAnalytics.MediaType(raw: request.titleType.rawValue)
        // A plain add lands on the Watchlist; so does a quick "Watchlist".
        if request.status == nil || request.status == .watchlist {
            _ = counted(written, .watchlistAdded(type, source: source))
        }
        return counted(written, .titleAdded(type))
    }

    /// Adds a title and, when asked, makes sure it ends up in the status
    /// asked for.
    ///
    /// The server's add leaves a title that is already in the library as it
    /// is, which is right for a bare add but not for "mark these watched"
    /// (#159): a title added a moment ago from the same results would stay
    /// on the watchlist. So for a quick status, one that did not stick is set
    /// with a second call.
    private func add(_ request: AddToWatchlist, forceStatus: Bool) async throws(APIFailure) {
        let item = try await client.addToLibrary(request)
        guard forceStatus, let wanted = request.status, item.status.rawValue != wanted.rawValue,
              let update = UpdateWatchlistItem.Status(rawValue: wanted.rawValue) else { return }
        statusChoices.add(item.id)
        _ = try await client.updateLibraryItem(itemId: item.id, UpdateWatchlistItem(status: update))
    }

    /// Reports a write to analytics once it is sent or queued (docs/ANALYTICS.md).
    /// Not on a replay from the queue: that is the same action, counted once.
    @discardableResult
    private func counted(_ written: Written, _ event: UsageAnalytics.Event) -> Written {
        switch written {
        case .sent, .queued: UsageAnalytics.log(event)
        case .failed: break
        }
        return written
    }

    /// ``counted(_:_:)`` for something watched, which also counts towards
    /// "has used the app for a while" (`ReviewPrompt`).
    private func viewing(_ written: Written, _ event: UsageAnalytics.Event) -> Written {
        switch written {
        case .sent, .queued: onViewing()
        case .failed: break
        }
        return counted(written, event)
    }

    /// Changes what the user has recorded about a title they added.
    ///
    /// Queued like everything else. The replay carries the rating as well as
    /// the status, which the case could not do until now -- a rating chosen
    /// offline used to reach the server as an update that set only the status.
    ///
    /// - Parameters:
    ///   - mediaType: what the title is, so a move to the Watchlist is
    ///     counted (with `source`); nil counts only a rating.
    ///   - source: where the change was made, for analytics.
    func updateLibraryItem(
        itemId: Int64,
        _ update: UpdateWatchlistItem,
        mediaType: UsageAnalytics.MediaType? = nil,
        source: UsageAnalytics.AddSource? = nil
    ) async -> Written {
        if update.status != nil { statusChoices.add(itemId) }
        let client = client
        let written = await write {
            _ = try await client.updateLibraryItem(itemId: itemId, update)
        } queueing: { id in
            .updateLibraryItem(
                id: id,
                itemId: itemId,
                status: update.status?.rawValue,
                rating: update.rating,
                clearRating: update.clearRating
            )
        }
        if let rating = update.rating { counted(written, .titleRated(rating)) }
        if update.status == .watchlist, let mediaType, let source {
            counted(written, .watchlistAdded(mediaType, source: source))
        }
        return written
    }

    /// A series put on hold or dropped from Up Next (#458). The widget loses
    /// it too, also while the change waits for a connection.
    func takeOffUpNext(itemId: Int64, titleId: Int64, _ status: UpdateWatchlistItem.Status) async -> Written {
        let written = await updateLibraryItem(itemId: itemId, UpdateWatchlistItem(status: status))
        leaveOutOfWidget(titleId, after: written)
        return written
    }

    /// - Parameter wasOnWatchlist: counted as a Watchlist removal rather than
    ///   a title removal (docs/ANALYTICS.md).
    func removeFromLibrary(
        itemId: Int64, mediaType: UsageAnalytics.MediaType, wasOnWatchlist: Bool
    ) async -> Written {
        statusChoices.add(itemId)
        comingUpFetchedAt = nil
        let client = client
        let written = await write {
            try await client.removeFromLibrary(itemId: itemId)
        } queueing: { id in
            .removeFromLibrary(id: id, itemId: itemId)
        }
        return counted(written, wasOnWatchlist ? .watchlistRemoved(mediaType) : .titleRemoved(mediaType))
    }

    // MARK: - Sync

    /// The changes that wait, for a screen that shows them already made.
    func waiting() -> [PendingMutation] { queue.pending() }

    /// Changes not yet accepted by the server. Zero almost always.
    func pendingCount() -> Int { queue.pending().count }

    /// Changes that were given up and that the user has not been told about
    /// yet. Kept with the queue, so a run nobody was watching is still told.
    func lostCount() -> Int { queue.lost() }

    /// The user has been told.
    func lostShown() { queue.lostShown() }

    /// Sends whatever is queued.
    ///
    /// Called when the app comes to the foreground, when the connection comes
    /// back, when a change has joined the queue, and when a list that loaded
    /// has shown that there is a connection. Not on a timer: a timer
    /// would either be too slow to feel immediate when the signal returns, or
    /// fast enough to be a battery cost for something that is usually a no-op.
    ///
    /// Not cancelled with its caller (#412). The caller is a screen, which
    /// goes away at every glance at Control Centre or the app switcher, and a
    /// request cut off there says nothing about the change it carried.
    @discardableResult
    func sync() async -> SyncEngine.Outcome {
        await Task { await run() }.value
    }

    /// One run through the queue, in its turn.
    private func run(kicked wasKicked: Bool = false) async -> SyncEngine.Outcome {
        let done = await leaving?()
        defer { done?() }
        await enter()
        defer { leave() }
        // From here on a new change asks for a run of its own: this one may
        // already be past the place where it would have seen it.
        if wasKicked { kicked = false }
        return await drain()
    }

    /// Whether a run has been asked for and has not had its turn yet.
    private var kicked = false

    /// Sends the queue soon, for a change that has just joined it.
    ///
    /// One run on its way is enough, however many changes join meanwhile: it
    /// takes whatever the queue holds when its turn comes.
    private func kick() {
        guard !kicked else { return }
        kicked = true
        Task { _ = await run(kicked: true) }
    }

    /// A list has come from the server, so there is a connection: what waits
    /// goes out now, not at the next return to the app (#533). A change that
    /// got no answer is queued without a run of its own, and somebody who
    /// stays and only reads would see it wait beside lists that load.
    ///
    /// Not while a change or a run is on its way. Nor for a change the
    /// server has failed on: that one has its connection, and Up Next, read
    /// every two minutes, would use up its tries in ten.
    private func serverAnswered() {
        guard !busy, let next = queue.pending().first, queue.attempts(of: next.id) == nil else { return }
        kick()
    }

    /// One run through the queue. Only ever called by whoever holds the turn.
    private func drain() async -> SyncEngine.Outcome {
        let user = generation
        let outcome = await SyncEngine(queue: queue) { [self] mutation in
            await replayed(mutation, for: user)
        }.sync()
        // Signed out meanwhile: what it sent was the previous user's, and
        // nothing of it is the next one's to hear about.
        guard generation == user else { return outcome }
        if outcome.sent > 0 {
            // An add or a removal that waited may be among them, so the
            // Coming up widget asks again at the next chance rather than up
            // to an hour later.
            comingUpFetchedAt = nil
        }
        if outcome.lost > 0 { queue.addLost(outcome.lost) }
        onSynced?(outcome, queue.pending().count, queue.lost())
        return outcome
    }

    /// One queued change, sent for the user the run began for.
    private func replayed(_ mutation: PendingMutation, for user: Int) async -> APIFailure? {
        // Signed out since this run began: what it read from the queue was
        // the previous user's, and must not go out under the next one's name.
        guard generation == user else { return .offline }
        let failure = await patient { [self] in await replay(mutation) }
        // Asked again after the answer, too: the queue is someone else's by
        // then, and nothing in it is this run's to remove.
        guard generation == user else { return .offline }
        if Self.arrived(failure) { accepted(mutation) }
        return failure
    }

    /// Whether the server has the change: it said so, or it answered with
    /// success in words this version of the app cannot read.
    private static func arrived(_ failure: APIFailure?) -> Bool {
        switch failure {
        case nil: true
        case .unexpected(let status?, _): (200..<300).contains(status)
        default: false
        }
    }

    // MARK: - Time to finish when the app is left

    /// Asks the system for time to finish, and returns what to call when
    /// done. Set by the app; a widget or a test has none.
    private var leaving: (@Sendable () async -> @Sendable () -> Void)?

    /// A mark tapped just before leaving the app is with the server, or on
    /// its way there, when iOS suspends the app a few seconds later. With
    /// this it is finished or queued first.
    func setBackgroundTime(_ begin: @escaping @Sendable () async -> @Sendable () -> Void) {
        leaving = begin
    }

    // MARK: - One change at a time (#412)

    /// Whether a write or a run through the queue is talking to the server.
    private var busy = false
    /// Those waiting for their turn, in the order they asked.
    private var waiters: [CheckedContinuation<Void, Never>] = []

    /// Waits for the turn. An actor alone does not give this: it lets another
    /// call in at every `await`, which is exactly where a new change used to
    /// overtake the queue.
    private func enter() async {
        guard busy else {
            busy = true
            return
        }
        await withCheckedContinuation { waiters.append($0) }
    }

    /// How many wait for their turn. For tests, which have no other way to
    /// know that a change has got as far as waiting.
    func waitingForTurn() -> Int { waiters.count }

    /// Hands the turn to whoever asked next.
    private func leave() {
        if waiters.isEmpty {
            busy = false
        } else {
            // Still busy: the turn goes straight to the next in line, so
            // nobody who asked later can slip in between.
            waiters.removeFirst().resume()
        }
    }

    /// Signing out must leave nothing of the previous user behind.
    ///
    /// That includes what is still under way (#412). A change that waits for
    /// its turn or for an answer when the user signs out is not queued
    /// afterwards, and a run through the queue sends nothing more: either
    /// would otherwise reach the server under the next user's name.
    func clearLocalData() {
        cache.evict(SnapshotCache.Key.library)
        cache.evict(SnapshotCache.Key.upNext)
        queue.clear()
        recent.clear()
        // The feed is one signed-out user's viewing sitting on the home screen
        // of a phone the next one is holding. It goes with everything else.
        feed.clear()
        comingUpFeed.clear()
        artwork.clear()
        comingUpFetchedAt = nil
        generation += 1
        reloadWidget()
    }

    /// Asks the system to redraw the widget.
    ///
    /// Hopped to the main actor rather than called from this one. `WidgetCenter`
    /// is a singleton from before Swift concurrency, and reaching it across an
    /// arbitrary actor boundary is exactly what complete checking rejects;
    /// reading `.shared` inside the hop means nothing crosses.
    ///
    /// `reloadAllTimelines` is the only way the app can reach a widget, and it
    /// is what makes "marked in the app, gone from the home screen" immediate
    /// rather than a matter of whenever the system next feels like it.
    private func reloadWidget() {
        Task { @MainActor in WidgetCenter.shared.reloadAllTimelines() }
    }

    /// Moves the feed past one episode and redraws, without a fetch.
    ///
    /// Marking from a title screen changes what Up Next would return, but
    /// nothing refetches it — so without this the home screen keeps offering an
    /// episode the user has just finished until they happen to open Home. The
    /// next real fetch replaces the whole feed; this only has to be right until
    /// then.
    private func advanceWidget(past episodeId: Int64) {
        feed.advance(past: episodeId)
        reloadWidget()
    }

    /// Takes a series off the widget after a catch-up or a season mark.
    ///
    /// The widget goes on showing what it was last given, and without a
    /// connection nothing gives it a new list: the series stayed there with
    /// an episode the mark covers, and a tap on it was queued behind the
    /// catch-up and filed as a rewatch (#412). Sent or queued both mean the
    /// user is done with those episodes; which one comes next only the
    /// server can say, so the row goes and comes back with the next list.
    private func leaveOutOfWidget(_ titleId: Int64, after written: Written) {
        switch written {
        case .sent, .queued:
            feed.remove(titleId: titleId)
            reloadWidget()
        case .failed:
            break
        }
    }

    /// Hands the widget what it draws.
    ///
    /// Only the fields the widget shows: it is a separate process with a small
    /// memory budget and no reason to decode a full API response.
    ///
    /// Artwork names go into the feed at once, whether or not the files exist
    /// yet: the widget draws a placeholder for a missing file, and the
    /// download below redraws it once the files are there.
    private func publishToWidget(_ entries: [UpNextResponse]) {
        var wanted: [ArtworkRequest] = []
        let episodes = entries.enumerated().map { index, entry in
            // Posters for the rows the large widget shows, and a still for the
            // one the small and medium sizes put behind the text.
            let poster = index < Self.widgetRows ? ArtworkRequest(entry.posterUrl, .poster) : nil
            // Two, so a mark from the widget moves up a row that has one.
            let still = index < 2 ? ArtworkRequest(entry.nextEpisodeStillUrl ?? entry.posterUrl, .still) : nil
            wanted += [poster, still].compactMap { $0 }
            return WidgetFeed.Episode(
                titleId: entry.titleId,
                episodeId: entry.nextEpisodeId,
                title: entry.primaryTitle,
                episodeCode: entry.nextEpisodeCode,
                episodeName: entry.nextEpisodeName,
                watchedEpisodes: entry.watchedEpisodes,
                airedEpisodes: entry.airedEpisodes,
                poster: poster?.name,
                still: still?.name,
                following: entry.following?.map {
                    WidgetFeed.Episode.Following(episodeId: $0.episodeId, code: $0.code, name: $0.name)
                }
            )
        }
        feed.write(WidgetFeed(entries: episodes, storedAt: .now))
        reloadWidget()
        let requests = wanted
        let started = generation
        Task { await downloadArtwork(requests, generation: started) }
    }

    /// Fetches the next two weeks of the calendar for the Coming up widget.
    ///
    /// At most once an hour unless `force`d; a failure leaves the last feed,
    /// which the widget keeps trimming day by day on its own.
    func refreshComingUpWidget(force: Bool = false, now: Date = .now) async {
        if !force, let last = comingUpFetchedAt, now.timeIntervalSince(last) < 60 * 60 { return }
        // Before the request, not after: the actor is reentrant, and two
        // calls in a row would otherwise both pass the check above.
        let previous = comingUpFetchedAt
        comingUpFetchedAt = now
        let started = generation
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: now)
        guard let end = calendar.date(byAdding: .day, value: Self.comingUpDays - 1, to: today),
              let responses = try? await client.comingUp(from: today, to: end) else {
            if generation == started { comingUpFetchedAt = previous }
            return
        }
        guard generation == started else { return }

        var wanted: [ArtworkRequest] = []
        let releases = ComingUpEntry.rows(from: responses, calendar: calendar)
            // Already watched (a screener, an early release): nothing to wait for.
            .filter { !$0.watched }
            .map { row in
                let poster = ArtworkRequest(row.response.posterUrl, .poster)
                if let poster { wanted.append(poster) }
                return ComingUpFeed.Release(
                    titleId: row.response.titleId,
                    title: row.response.primaryTitle,
                    episodeLine: row.episodeLine,
                    day: ComingUpFeed.dayString(row.day, calendar: calendar),
                    serviceName: row.response.serviceName,
                    badge: KindBadge.text(for: row.kind),
                    artwork: poster?.name
                )
            }
        comingUpFeed.write(ComingUpFeed(releases: releases, storedAt: now))
        reloadWidget()
        // The posters the large size shows, and a few more for the rows that
        // move up as days pass with the app closed.
        await downloadArtwork(Array(wanted.prefix(Self.comingUpRows * 2)), generation: started)
    }

    /// Rows the large Up Next widget shows; posters beyond them are never drawn.
    private static let widgetRows = 4
    /// How far ahead the Coming up widget looks. The large size shows a week;
    /// two keep it useful when the app is not opened for days.
    private static let comingUpDays = 14
    /// Rows the large Coming up widget shows.
    private static let comingUpRows = 5

    /// One image a widget wants, and the file it is kept in.
    private struct ArtworkRequest: Hashable {
        let url: URL
        let name: String
        let size: WidgetArtwork.Size

        init?(_ string: String?, _ size: WidgetArtwork.Size) {
            guard let string, let url = URL(string: string), url.scheme == "https",
                  let name = WidgetArtwork.name(for: url, size: size) else { return nil }
            self.url = url
            self.name = name
            self.size = size
        }
    }

    /// The bytes at `url`, or nil for anything but a 200.
    private static func image(at url: URL) async -> Data? {
        guard let (data, response) = try? await URLSession.shared.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return data
    }

    /// Downloads what is missing, redraws if anything arrived, and deletes
    /// images that neither feed names any more.
    private func downloadArtwork(_ wanted: [ArtworkRequest], generation started: Int) async {
        guard generation == started else { return }
        var arrived = false
        for request in Set(wanted) where !artwork.exists(request.name) {
            // The larger rendition first, then the URL as the server sent it,
            // in case TMDB does not serve that size for this image.
            let source = WidgetArtwork.sourceURL(for: request.url, size: request.size)
            var fetched = await Self.image(at: source)
            if fetched == nil, source != request.url { fetched = await Self.image(at: request.url) }
            guard let data = fetched else { continue }
            // Signed out while this was downloading: write nothing.
            guard generation == started else { return }
            if artwork.store(data, as: request.name, size: request.size) { arrived = true }
        }
        guard generation == started else { return }
        let named = (feed.read()?.entries ?? []).flatMap { [$0.poster, $0.still] }
            + (comingUpFeed.read()?.releases ?? []).map(\.artwork)
        artwork.prune(keeping: Set(named.compactMap { $0 }))
        if arrived { reloadWidget() }
    }

    // MARK: - Internals

    /// Long enough that two phones cannot collide, short enough for the field.
    private static func newClientRef() -> String { UUID().uuidString }

    /// Told how many changes wait whenever one is queued, so the sync line
    /// shows at once rather than on the next return to the foreground.
    private var onQueued: (@Sendable (Int) -> Void)?

    func setOnQueued(_ handler: @escaping @Sendable (Int) -> Void) {
        onQueued = handler
    }

    /// Told how each run through the queue ended, how many changes still
    /// wait and how many were given up without the user having been told,
    /// whoever started the run: the return to the foreground, the connection
    /// coming back, or a change that found others waiting. What was sent
    /// changes what the screens should show, and what was lost is something
    /// the user is owed a word about.
    private var onSynced: (@Sendable (SyncEngine.Outcome, Int, Int) -> Void)?

    func setOnSynced(_ handler: @escaping @Sendable (SyncEngine.Outcome, Int, Int) -> Void) {
        onSynced = handler
    }

    /// Any change but a mark of one episode.
    private func write(
        _ operation: @escaping @Sendable () async throws -> Void,
        queueing build: @escaping @Sendable (Int64) -> PendingMutation
    ) async -> Written {
        await write(episode: nil) { _ in try await operation() } queueing: { id, _ in build(id) }
    }

    /// One change, in its turn.
    ///
    /// While other changes wait, this one joins them at once and the caller
    /// is told it is kept: it is on disk before anything is asked of the
    /// network, and the run that sends the queue takes it along. Only with
    /// nothing waiting is it sent directly, so that a refusal can be shown on
    /// the screen the change was made on.
    ///
    /// Not cancelled with its caller: a change is made on a screen, and the
    /// screen may be gone a moment later (marked, then straight back to the
    /// list). A change dropped half-way would be neither sent nor kept. It
    /// always ends, since every call in it has a time limit: ``patience``,
    /// or a renewal of the session's own if one is under way just then.
    ///
    /// - Parameters:
    ///   - episode: for a mark of one episode, the episode, so that a
    ///     viewing of it sent a moment ago is used again.
    ///   - operation: the call that makes the change. Untyped `throws` rather
    ///     than `throws(APIFailure)`: Swift infers a closure literal's thrown
    ///     type as `any Error` even when the parameter declares a typed
    ///     throw, so the mapping happens below instead. Not made at all
    ///     while older changes wait: this one then waits behind them.
    ///   - build: the change as the queue keeps it, should it have to wait.
    private func write(
        episode: Int64?,
        _ operation: @escaping @Sendable (RecentMarks.Viewing) async throws -> Void,
        queueing build: @escaping @Sendable (Int64, RecentMarks.Viewing) -> PendingMutation
    ) async -> Written {
        // Minted here, before the first attempt, and reused by every replay
        // of it: a reference made at send time would be a new one each try,
        // which is the same as having none.
        let fresh = RecentMarks.Viewing(clientRef: Self.newClientRef(), watchedAt: .now)
        let user = generation
        return await Task {
            await written(by: user, episode: episode, fresh: fresh, operation, build)
        }.value
    }

    private func written(
        by user: Int,
        episode: Int64?,
        fresh: RecentMarks.Viewing,
        _ operation: @escaping @Sendable (RecentMarks.Viewing) async throws -> Void,
        _ build: @escaping @Sendable (Int64, RecentMarks.Viewing) -> PendingMutation
    ) async -> Written {
        if let kept = joined(by: user, episode: episode, fresh: fresh, build) { return kept }
        let done = await leaving?()
        defer { done?() }
        await enter()
        defer { leave() }
        // Whoever had the turn left something behind: the connection or the
        // server has just failed them, and this change is not tried past
        // theirs.
        if let kept = joined(by: user, episode: episode, fresh: fresh, build) { return kept }
        guard generation == user else { return .signedOut }

        let viewing = settled(episode, fresh)
        let failure = await patient {
            do {
                try await operation(viewing)
                return nil
            } catch let answer as APIFailure {
                return answer
            } catch {
                return .unexpected(status: nil, message: error.localizedDescription)
            }
        }
        guard generation == user else { return .signedOut }
        // Done, also when this version of the app cannot read what the
        // server said about it.
        if Self.arrived(failure) {
            accepted(build(0, viewing))
            return .sent
        }
        guard let failure else { return .sent }
        if failure.unanswered {
            // No connection, or no answer for another reason of the
            // connection's own. Just tried, so no run is asked for: it goes
            // with the next return of the connection or of the app.
            queue.enqueue { id in build(id, viewing) }
            onQueued?(queue.pending().count)
            return .queued
        }
        // Anything the server actually answered is a real failure. Queueing
        // a rejected change would replay it later and be rejected again.
        return .failed(failure)
    }

    /// The reference and time a mark goes out under: those of the viewing
    /// the server took a moment ago for this episode, if there is one.
    private func settled(_ episode: Int64?, _ fresh: RecentMarks.Viewing) -> RecentMarks.Viewing {
        guard let episode else { return fresh }
        return recent.viewing(of: episode) ?? fresh
    }

    /// Queues the change behind those that wait, when any do, and asks for
    /// the queue to be sent.
    ///
    /// - Returns: nil when nothing waits and the change may be sent.
    private func joined(
        by user: Int,
        episode: Int64?,
        fresh: RecentMarks.Viewing,
        _ build: @Sendable (Int64, RecentMarks.Viewing) -> PendingMutation
    ) -> Written? {
        // Not for whoever signs in after the one who made it.
        guard generation == user else { return .signedOut }
        let viewing = settled(episode, fresh)
        guard queue.enqueueBehindWaiting({ id in build(id, viewing) }) != nil else { return nil }
        onQueued?(queue.pending().count)
        kick()
        return .queued
    }

    /// What a call came to, or that it has not said anything in time.
    private enum Reply: Sendable {
        case answered(APIFailure?)
        case silent
    }

    /// One call, with a time limit.
    ///
    /// A change that has had no answer after ``patience`` is treated like one
    /// that could not be sent: it is queued, and the user is not left
    /// watching a spinner for as long as the connection cares to stall. Safe
    /// because every change can be sent twice to the same end, which is what
    /// the queue relies on anyway.
    ///
    /// The call is told to stop and then waited for. A request stops at
    /// once. A renewal of the session that the call has joined does not, so
    /// with an access token that has just expired on a stalled connection
    /// this takes as long as that renewal allows itself.
    private func patient(_ call: @escaping @Sendable () async -> APIFailure?) async -> APIFailure? {
        let patience = patience
        let reply = await withTaskGroup(of: Reply.self, returning: Reply.self) { group in
            group.addTask {
                let failure = await call()
                return Reply.answered(failure)
            }
            group.addTask {
                try? await Task.sleep(for: patience)
                return Reply.silent
            }
            let first = await group.next() ?? .silent
            // The one still at work is told to stop: the call gives up its
            // request, or the clock is put away.
            group.cancelAll()
            return first
        }
        switch reply {
        case .answered(let failure): return failure
        case .silent: return .offline
        }
    }

    private func replay(_ mutation: PendingMutation) async -> APIFailure? {
        do {
            switch mutation {
            // The stored timestamp, not "now": replaying with the current time
            // would file episodes watched last night as watched the moment the
            // train reached signal.
            case .markEpisodeWatched(_, let episodeId, _, let watchedAt, let clientRef):
                _ = try await client.markEpisodeWatched(
                    episodeId: episodeId, watchedAt: watchedAt, clientRef: clientRef)
            case .logFilmWatched(_, let titleId, let watchedAt, let clientRef):
                _ = try await client.logFilmWatched(
                    titleId: titleId, watchedAt: watchedAt, clientRef: clientRef)
            case .unmarkEpisode(_, let episodeId, let undo):
                try await client.unmarkEpisode(episodeId: episodeId, undo: undo == true)
            case .reviewEpisode(_, let episodeId, let rating, let mood, let note):
                _ = try await client.reviewEpisodeWatch(
                    episodeId: episodeId,
                    ReviewWatch(mood: mood.flatMap(ReviewWatch.Mood.init(rawValue:)), note: note, rating: rating))
            case .markWatchedUpTo(_, let episodeId, _, let watchedAt):
                _ = try await client.markWatchedUpTo(episodeId: episodeId, watchedAt: watchedAt)
            case .markSeasonWatched(_, let titleId, let seasonNumber, let watchedAt):
                _ = try await client.markSeasonWatched(
                    titleId: titleId, seasonNumber: seasonNumber, watchedAt: watchedAt)
            case .addToLibrary(_, let providerId, let titleType, let status, let forceStatus):
                guard let type = AddToWatchlist.TitleType(rawValue: titleType) else {
                    // Written by a version that knew a type this one does not.
                    // Permanent, so report it as such and let it be dropped.
                    return .notFound
                }
                // Argument order follows the generated initialiser
                // (providerId, status, titleType), which Swift enforces.
                try await add(AddToWatchlist(
                    providerId: providerId,
                    status: status.flatMap(AddToWatchlist.Status.init(rawValue:)),
                    titleType: type
                ), forceStatus: forceStatus == true)
            case .updateLibraryItem(_, let itemId, let status, let rating, let clearRating):
                _ = try await client.updateLibraryItem(
                    itemId: itemId,
                    UpdateWatchlistItem(
                        clearRating: clearRating,
                        rating: rating,
                        status: status.flatMap(UpdateWatchlistItem.Status.init(rawValue:))
                    )
                )
            case .removeFromLibrary(_, let itemId):
                try await client.removeFromLibrary(itemId: itemId)
            }
            return nil
        } catch {
            return error
        }
    }
}

/// Counts how often a status was chosen, by library entry.
final class StatusChoices: @unchecked Sendable {

    private let lock = NSLock()
    private var counts: [Int64: Int] = [:]

    func count(of itemId: Int64) -> Int {
        lock.withLock { counts[itemId, default: 0] }
    }

    func add(_ itemId: Int64) {
        lock.withLock { counts[itemId, default: 0] += 1 }
    }
}

/// A list as a screen shows it.
struct ListRead<Row: Sendable>: Sendable {
    let rows: [Row]
    /// The server could not be reached, so this is the list as last seen
    /// (#439): good to show, and still to be asked for.
    let isKeptCopy: Bool
}
