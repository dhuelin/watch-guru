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
/// still waits: what waits is sent first, and if it cannot be, the new change
/// waits behind it. A status set once the signal is back would otherwise be
/// undone by the older one from the tunnel, replayed after it.
actor OfflineClient {

    /// What happened to a change the user made.
    enum Written: Equatable {
        /// The server has it.
        case sent
        /// Stored locally; it will be sent when there is a network.
        case queued
        /// The server refused it, and the user needs to know.
        case failed(APIFailure)
    }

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

    init(
        client: WatchGuruClient,
        cache: SnapshotCache,
        queue: MutationQueue,
        feed: WidgetFeedStore = WidgetFeedStore(),
        comingUpFeed: ComingUpFeedStore = ComingUpFeedStore(),
        artwork: WidgetArtwork = WidgetArtwork()
    ) {
        self.client = client
        self.cache = cache
        self.queue = queue
        self.feed = feed
        self.comingUpFeed = comingUpFeed
        self.artwork = artwork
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
        do {
            let started = generation
            // Locals, so the closure below takes nothing of the actor with it.
            let client = client
            let size = Self.libraryPageSize
            let items = try await PagedRows<WatchlistItemResponse>.readAll(
                pageSize: size, maxPages: Self.libraryMaxPages, id: { $0.id }
            ) { (page: Int) async throws(APIFailure) -> [WatchlistItemResponse] in
                try await client.library(status: status, page: page, size: size)
            }
            // Signed out while this was in flight: hand it back, keep nothing.
            guard generation == started else { return items }
            // Only the unfiltered list is cached: it is what the app opens on,
            // and caching every filter would store overlapping copies of the
            // same rows.
            if status == nil { cache.put(SnapshotCache.Key.library, items) }
            return items
        } catch {
            if case .offline = error, status == nil,
               let cached: SnapshotCache.Cached<[WatchlistItemResponse]> =
                    cache.get(SnapshotCache.Key.library) {
                return cached.value
            }
            throw error
        }
    }

    func upNext(limit: Int = 20) async throws(APIFailure) -> [UpNextResponse] {
        do {
            let started = generation
            let entries = try await client.upNext(limit: limit)
            // Signed out while this was in flight: hand it back, keep nothing.
            guard generation == started else { return entries }
            cache.put(SnapshotCache.Key.upNext, entries)
            let shown = withoutWaiting(entries)
            publishToWidget(shown)
            // Not awaited: Home shows Up Next now, and the calendar for the
            // widget follows in the background.
            Task { await refreshComingUpWidget() }
            return shown
        } catch {
            if case .offline = error,
               let cached: SnapshotCache.Cached<[UpNextResponse]> =
                    cache.get(SnapshotCache.Key.upNext) {
                return withoutWaiting(cached.value)
            }
            throw error
        }
    }

    /// Up Next without the episodes whose mark waits in the queue (#412).
    ///
    /// The server does not know about those marks yet, and the last snapshot
    /// is older still, so both go on offering an episode the user has already
    /// marked. Tapping it again was how a tunnel turned into rewatches. Which
    /// episode comes after it only the server can say, so the card goes and
    /// comes back with the next episode once the mark has been sent.
    private func withoutWaiting(_ entries: [UpNextResponse]) -> [UpNextResponse] {
        let waiting = Set(queue.pending().compactMap { mutation -> Int64? in
            switch mutation {
            case .markEpisodeWatched(_, let episodeId, _, _, _), .markWatchedUpTo(_, let episodeId): episodeId
            default: nil
            }
        })
        return waiting.isEmpty ? entries : entries.filter { !waiting.contains($0.nextEpisodeId) }
    }

    // MARK: - Writes

    /// - Parameter source: where the mark was made, for analytics.
    func markEpisodeWatched(
        episodeId: Int64, titleId: Int64, source: UsageAnalytics.EpisodeSource
    ) async -> Written {
        // A mark of this episode that still waits is this same viewing (a
        // card that still offered it, a second tap on the widget): its time
        // and its reference are used again, so the server files one viewing
        // whichever of the two arrives, or both (#412).
        let waiting = queue.waitingMark(episodeId: episodeId)
        let watchedAt = waiting?.watchedAt ?? Date.now
        // Minted before the first attempt and reused by every replay of it: a
        // reference made at send time would be a new one each try, which is the
        // same as having none.
        let clientRef = waiting?.clientRef ?? Self.newClientRef()
        let written = await write {
            _ = try await client.markEpisodeWatched(
                episodeId: episodeId, watchedAt: watchedAt, clientRef: clientRef)
        } queueing: { id in
            .markEpisodeWatched(
                id: id, episodeId: episodeId, titleId: titleId,
                watchedAt: watchedAt, clientRef: clientRef)
        }
        // Sent and queued both mean the user is done with this episode. A
        // refusal does not: the episode really is still next, and advancing the
        // home screen would hide that.
        switch written {
        case .sent, .queued: advanceWidget(past: episodeId)
        case .failed: break
        }
        return counted(written, .episodeWatched(source))
    }

    /// Logs a film, on the date the user says they watched it.
    ///
    /// Queued like everything else, which is why the reference matters more
    /// here than anywhere: a film log is not idempotent server-side — a second
    /// one is a rewatch — so without it a reply lost on a train would become a
    /// film the user watched twice.
    func logFilmWatched(titleId: Int64, watchedAt: Date) async -> Written {
        let clientRef = Self.newClientRef()
        let written = await write {
            _ = try await client.logFilmWatched(
                titleId: titleId, watchedAt: watchedAt, clientRef: clientRef)
        } queueing: { id in
            .logFilmWatched(id: id, titleId: titleId, watchedAt: watchedAt, clientRef: clientRef)
        }
        return counted(written, .filmWatched)
    }

    /// Unticks episodes for an undo (#224).
    ///
    /// In order like every change: what waits in the queue is sent first, so
    /// an unmark never lands ahead of the mark it takes back; if the queue
    /// cannot be sent, the unmarks wait behind it.
    ///
    /// - Returns: false if the server refused any of them.
    func unmark(_ episodeIds: [Int64]) async -> Bool {
        var worked = true
        for id in episodeIds {
            if case .failed = await unmarkEpisode(episodeId: id) { worked = false }
        }
        return worked
    }

    func unmarkEpisode(episodeId: Int64) async -> Written {
        await write {
            try await client.unmarkEpisode(episodeId: episodeId)
        } queueing: { id in
            .unmarkEpisode(id: id, episodeId: episodeId)
        }
    }

    func markWatchedUpTo(episodeId: Int64) async -> Written {
        let written = await write {
            _ = try await client.markWatchedUpTo(episodeId: episodeId)
        } queueing: { id in
            .markWatchedUpTo(id: id, episodeId: episodeId)
        }
        return counted(written, .episodesCaughtUp)
    }

    func markSeasonWatched(titleId: Int64, seasonNumber: Int) async -> Written {
        let written = await write {
            _ = try await client.markSeasonWatched(titleId: titleId, seasonNumber: seasonNumber)
        } queueing: { id in
            .markSeasonWatched(id: id, titleId: titleId, seasonNumber: seasonNumber)
        }
        return counted(written, .seasonWatched)
    }

    /// - Parameter forceStatus: make the requested status win over an entry
    ///   already in the library (a quick status, #159). Off for a plain add,
    ///   which leaves an existing entry as the server has it.
    /// - Parameter source: where the add was made, for analytics.
    func addToLibrary(
        _ request: AddToWatchlist, forceStatus: Bool = false, source: UsageAnalytics.AddSource
    ) async -> Written {
        // The library changed, so the Coming up widget refetches at the next
        // chance rather than up to an hour later (#281).
        comingUpFetchedAt = nil
        let written = await write {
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

    /// - Parameter wasOnWatchlist: counted as a Watchlist removal rather than
    ///   a title removal (docs/ANALYTICS.md).
    func removeFromLibrary(
        itemId: Int64, mediaType: UsageAnalytics.MediaType, wasOnWatchlist: Bool
    ) async -> Written {
        comingUpFetchedAt = nil
        let written = await write {
            try await client.removeFromLibrary(itemId: itemId)
        } queueing: { id in
            .removeFromLibrary(id: id, itemId: itemId)
        }
        return counted(written, wasOnWatchlist ? .watchlistRemoved(mediaType) : .titleRemoved(mediaType))
    }

    // MARK: - Sync

    /// Changes not yet accepted by the server. Zero almost always.
    func pendingCount() -> Int { queue.pending().count }

    /// Sends whatever is queued.
    ///
    /// Called when the app comes to the foreground, when the connection comes
    /// back, and before any new change is sent, not on a timer: a timer
    /// would either be too slow to feel immediate when the signal returns, or
    /// fast enough to be a battery cost for something that is usually a no-op.
    @discardableResult
    func sync() async -> SyncEngine.Outcome {
        await enter()
        defer { leave() }
        return await drain()
    }

    /// One run through the queue. Only ever called by whoever holds the turn.
    private func drain() async -> SyncEngine.Outcome {
        let outcome = await SyncEngine(queue: queue) { [self] mutation in
            await replay(mutation)
        }.sync()
        if outcome.sent > 0 {
            // An add or a removal that waited may be among them, so the
            // Coming up widget asks again at the next chance rather than up
            // to an hour later.
            comingUpFetchedAt = nil
        }
        report(outcome)
        return outcome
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
    func clearLocalData() {
        cache.evict(SnapshotCache.Key.library)
        cache.evict(SnapshotCache.Key.upNext)
        queue.clear()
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

    /// Drops one episode from the feed and redraws, without a fetch.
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
                still: still?.name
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

    /// Told how each run through the queue ended and how many changes still
    /// wait, whoever started it: the return to the foreground, the connection
    /// coming back, or a change that found others waiting. What was sent
    /// changes what the screens should show, and what was lost is something
    /// the user is owed a word about.
    private var onSynced: (@Sendable (SyncEngine.Outcome, Int) -> Void)?
    /// Runs that ended before anyone was listening. The first sync follows
    /// the launch closely, and what it lost must not go unsaid.
    private var unreported: [SyncEngine.Outcome] = []

    func setOnSynced(_ handler: @escaping @Sendable (SyncEngine.Outcome, Int) -> Void) {
        onSynced = handler
        let waitingCount = queue.pending().count
        for outcome in unreported { handler(outcome, waitingCount) }
        unreported = []
    }

    private func report(_ outcome: SyncEngine.Outcome) {
        guard let onSynced else {
            // Only what somebody has to hear of is worth keeping.
            if outcome.lost > 0 { unreported.append(outcome) }
            return
        }
        onSynced(outcome, queue.pending().count)
    }

    /// - Parameter operation: untyped `throws` rather than `throws(APIFailure)`.
    ///   Swift infers a closure literal's thrown type as `any Error` even when
    ///   the parameter declares a typed throw, so declaring the narrower type
    ///   here only produced "invalid conversion of thrown error type" at every
    ///   call site. The mapping happens below instead.
    ///
    /// One change, in its turn: not made at all while older changes wait and
    /// cannot be sent. This one then waits behind them.
    private func write(
        _ operation: () async throws -> Void,
        queueing build: (Int64) -> PendingMutation
    ) async -> Written {
        await enter()
        defer { leave() }
        if !queue.pending().isEmpty {
            _ = await drain()
            if !queue.pending().isEmpty { return queued(build) }
        }
        do {
            try await operation()
            return .sent
        } catch let failure as APIFailure {
            if case .offline = failure { return queued(build) }
            // Anything the server actually answered is a real failure. Queueing
            // a rejected change would replay it later and be rejected again.
            return .failed(failure)
        } catch {
            return .failed(.unexpected(status: nil, message: error.localizedDescription))
        }
    }

    private func queued(_ build: (Int64) -> PendingMutation) -> Written {
        queue.enqueue(build)
        onQueued?(queue.pending().count)
        return .queued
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
            case .unmarkEpisode(_, let episodeId):
                try await client.unmarkEpisode(episodeId: episodeId)
            case .markWatchedUpTo(_, let episodeId):
                _ = try await client.markWatchedUpTo(episodeId: episodeId)
            case .markSeasonWatched(_, let titleId, let seasonNumber):
                _ = try await client.markSeasonWatched(titleId: titleId, seasonNumber: seasonNumber)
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
