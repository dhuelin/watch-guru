import Foundation
import WatchGuruAPI

/// The app's single door to the backend.
///
/// Views never touch the generated API types directly. Everything here throws
/// ``APIFailure``, so no screen handles an HTTP status code, and the mapping
/// from "what went wrong" to "what the user is told" is made once.
///
/// An actor because the bearer token is mutable shared state: it changes on
/// sign-in and sign-out while requests may be in flight.
actor WatchGuruClient {

    private let tokens: TokenStore

    /// Exchanges a refresh token for a new session. ``SessionClient/refresh``
    /// in the app; a closure so a test can answer in its place.
    private let renew: @Sendable (String) async -> Renewal
    private let configuration: WatchGuruAPIAPIConfiguration

    /// The renewal in progress, if any.
    ///
    /// Refresh tokens rotate, and two renewals with one token get two answers
    /// of which only one can go on: the other ends the session at its next
    /// renewal. Two calls that 401 at the same moment must therefore produce
    /// one renewal, not two — so the second joins the first rather than
    /// starting its own. The check-and-set is safe because it runs without an
    /// `await` between reading and writing, so the actor cannot interleave
    /// another task in the middle.
    private var renewal: Task<(outcome: Renewal, ended: Bool), Never>?

    /// Asks the system for time to finish, and returns what to call when
    /// done. The app's; a widget and most tests have none.
    private let leaving: (@Sendable () async -> @Sendable () -> Void)?

    /// Called when the refresh token is refused. Not transient: it means
    /// revoked, expired, or detected as reused, and the user must sign in
    /// again.
    private var onSessionLost: (@Sendable () -> Void)?

    /// - Parameters:
    ///   - renew: answers a renewal in place of `sessions`; for tests.
    ///   - requests: makes the requests in place of the generated client's
    ///     own URL session; for tests that need a server that answers.
    ///   - backgroundTime: asks the system for time to finish a renewal when
    ///     the app is left, and returns what to call when it is done.
    init(
        baseURL: URL,
        tokens: TokenStore,
        sessions: SessionClient? = nil,
        renew: (@Sendable (String) async -> Renewal)? = nil,
        requests: RequestBuilderFactory? = nil,
        backgroundTime: (@Sendable () async -> @Sendable () -> Void)? = nil
    ) {
        self.tokens = tokens
        self.leaving = backgroundTime
        let sessions = sessions ?? SessionClient(baseURL: baseURL)
        self.renew = renew ?? { await sessions.refresh(refreshToken: $0) }
        // A configuration of our own rather than the shared singleton, so tests
        // and previews can hold several clients without fighting over global
        // state.
        self.configuration = WatchGuruAPIAPIConfiguration(basePath: baseURL.absoluteString)
        // Set once: iOS relaunches the app when its language is changed, so
        // there is no running client for a switch to go stale in.
        self.configuration.customHeaders[ContentLanguage.header] = ContentLanguage.current()
        // Method, path, status and time of the last calls, for Diagnostics (#323).
        self.configuration.interceptor = APILogInterceptor(log: .shared)
        self.configuration.requestBuilderFactory = requests ?? PatientRequests()
    }

    func setOnSessionLost(_ handler: @escaping @Sendable () -> Void) {
        onSessionLost = handler
    }

    /// Refreshes the Authorization header from the token store.
    ///
    /// Applied before each call rather than once at construction, so a sign-in
    /// or sign-out takes effect on the very next request without rebuilding the
    /// client.
    private func applyAuthorization() {
        if let session = tokens.tokens() {
            configuration.customHeaders["Authorization"] = "Bearer \(session.accessToken)" // not copy
        } else {
            configuration.customHeaders.removeValue(forKey: "Authorization") // not copy
        }
    }

    /// Renews the session, joining a renewal already under way.
    ///
    /// Only a refusal ends the session (#406). A renewal that could not be
    /// made (no connection, a server error, an answer that cannot be read)
    /// says nothing about the token: the session is kept, so a deploy or a
    /// short outage does not sign out everyone who opens the app just then.
    ///
    /// - Parameter presented: the refresh token the caller believes is current.
    ///   If the store has moved on, another call already renewed and this one
    ///   takes that result instead of spending a second, rotated token.
    private func renewSession(presented: String) async -> Renewal {
        if let existing = renewal {
            return await existing.value.outcome
        }
        if let current = tokens.tokens(), current.refreshToken != presented {
            // Renewed while this call was in flight. `recover` already catches
            // this by the access token sent (#389); kept as a defence, since
            // spending a rotated refresh token twice can end the session.
            return .renewed(current)
        }

        // Saved inside the task, before anyone awaiting it resumes (#389).
        // Saved after the await instead, a call that joined this renewal could
        // run first, read the old access token back from the store and retry
        // with it: a second 401, and at launch, when every screen's first call
        // is refused at once, Up Next's error page.
        // A refused session goes in there too, or a call that joined could
        // send its token once more.
        //
        // With time from the system: a phone locked before the answer lands
        // would leave the old token spent and the new one unread, and once
        // the server's window for a repeat is over that ends the session
        // (#496).
        let task = Task { [renew, tokens, leaving] () -> (outcome: Renewal, ended: Bool) in
            let done = await leaving?()
            defer { done?() }
            let outcome = await renew(presented)
            // Signed out while the renewal was on the way: the answer must
            // not sign them back in.
            if case .renewed(let renewed) = outcome, tokens.tokens()?.refreshToken == presented {
                tokens.save(renewed)
            }
            // Only the session that was refused is lost, not one the user
            // started while the renewal was on its way.
            let ended = outcome == .refused && tokens.tokens()?.refreshToken == presented
            if ended { tokens.clear() }
            return (outcome, ended)
        }
        renewal = task
        defer { renewal = nil }

        let (outcome, ended) = await task.value
        if ended {
            // Whoever signs in next must not inherit this user's Friends status.
            forgetSocialStatus()
            onSessionLost?()
        }
        return outcome
    }

    /// What a failed call does next: nil to try it once more, with a session
    /// that is good again, or the failure to report.
    ///
    /// Only `.unauthorised` is worth a renewal, and only once — a retry that
    /// is refused again means the fresh token was rejected too, and renewing a
    /// second time cannot change that.
    ///
    /// A call refused with an access token that has since been replaced (it
    /// went out before another call's renewal finished) retries with the new
    /// one rather than spending the refresh token again.
    ///
    /// Only as the account that sent it (#682): a call of one person that is
    /// refused after another signed in is over, or it would change, or delete,
    /// something of theirs.
    ///
    /// Not private, so a test can drive a renewal without a server.
    /// - Parameter sent: the access token the refused call carried.
    func recover(from failure: APIFailure, sent: String?) async -> APIFailure? {
        guard case .unauthorised = failure, let current = tokens.tokens() else { return failure }
        if let sent, current.accessToken != sent { return isAccount(of: sent) ? nil : failure }
        let outcome = await renewSession(presented: current.refreshToken)
        // Asked again: the renewal took a while.
        if case .renewed = outcome, let sent, !isAccount(of: sent) { return failure }
        return WatchGuruClient.failure(after: outcome, of: failure)
    }

    /// Whether the session now is one of the account this access token is of.
    private func isAccount(of sent: String) -> Bool {
        tokens.tokens()?.accountId == Tokens.accountId(in: sent)
    }

    /// What a refused call reports once its renewal has answered; nil when it
    /// can be tried again.
    ///
    /// A renewal that could not be made fails the call as what stopped it
    /// (offline, a server error) and not as a refused session: the screen then
    /// shows its offline state or tries again, and nothing says "sign in".
    static func failure(after renewal: Renewal, of refused: APIFailure) -> APIFailure? {
        switch renewal {
        case .renewed: return nil
        case .refused: return refused
        // No answer came, so to the user it is the connection.
        case .unanswered: return .offline
        case .unavailable(let stoppedBy): return stoppedBy
        }
    }

    // MARK: - Profile

    func profile() async throws(APIFailure) -> UserResponse {
        try await run { try await MeControllerAPI.getProfile(apiConfiguration: $0) }
    }

    func updateProfile(_ update: UpdateProfile) async throws(APIFailure) -> UserResponse {
        let user = try await run { try await MeControllerAPI.updateProfile(updateProfile: update, apiConfiguration: $0) }
        if update.region != nil { UsageAnalytics.log(.settingsChanged(.region)) }
        return user
    }

    func deleteAccount() async throws(APIFailure) {
        try await runVoid { try await MeControllerAPI.deleteAccount(apiConfiguration: $0) }
    }

    // MARK: - Catalogue

    /// The backend answers queries shorter than two characters with an empty
    /// page rather than an error, so the UI needs no matching rule — but it
    /// debounces anyway, because a request per keystroke is wasteful even when
    /// it is cheap.
    /// - Parameter anime: only anime (#263); the server reads a few pages to find them.
    func search(_ query: String, page: Int = 1, anime: Bool = false) async throws(APIFailure) -> SearchResponse {
        try await run {
            try await TitleControllerAPI.searchTitles(query: query, page: page, anime: anime ? true : nil, apiConfiguration: $0)
        }.openable
    }

    /// What people are watching this week.
    ///
    /// The answer to an empty search box: a tracker that shows nothing until a
    /// title is typed asks a new user to already know what they want.
    func trending(page: Int = 1) async throws(APIFailure) -> SearchResponse {
        try await run { try await TitleControllerAPI.getTrending(page: page, apiConfiguration: $0) }.openable
    }

    /// Popular anime series (#263): the empty box under Search's Anime scope.
    func popularAnime(page: Int = 1) async throws(APIFailure) -> SearchResponse {
        try await run { try await TitleControllerAPI.getPopularAnime(page: page, apiConfiguration: $0) }.openable
    }

    func title(_ id: Int64) async throws(APIFailure) -> TitleResponse {
        try await run { try await TitleControllerAPI.getTitle(titleId: id, apiConfiguration: $0) }
    }

    /// The catalogue's own record of a title known only by its provider id.
    ///
    /// A search or trending hit carries TMDB's id, not ours, and the two are
    /// different number spaces that happen to share a type. Importing is how
    /// one becomes the other: the server fetches the title if it has never seen
    /// it and returns the existing row if it has, so calling this for a title
    /// already in the catalogue costs a lookup rather than a duplicate.
    func importTitle(
        providerId: Int64,
        titleType: TitleControllerAPI.TitleType_importTitle
    ) async throws(APIFailure) -> TitleResponse {
        try await run {
            try await TitleControllerAPI.importTitle(
                titleType: titleType, providerId: providerId, apiConfiguration: $0)
        }
    }

    // MARK: - Taste setup

    /// What the swipe setup knows so far, and whether it was ever done.
    func tasteProfile() async throws(APIFailure) -> TasteProfileResponse {
        var profile = try await run { try await TasteControllerAPI.getTasteProfile(apiConfiguration: $0) }
        // Without the genres this build has no name for (#438); saving the
        // picks could not send them either.
        profile.genres.removeAll { $0 == .unknownDefaultOpenApi }
        profile.topGenres.removeAll { $0.genre == .unknownDefaultOpenApi }
        UsageAnalytics.set(.onboarded, profile.onboardedAt == nil ? "no" : "yes")
        return profile
    }

    /// The next cards of the taste deck, best first.
    func tasteDeck(count: Int = 10) async throws(APIFailure) -> [TasteCard] {
        try await run { try await TasteControllerAPI.getTasteDeck(count: count, apiConfiguration: $0) }.cards
            // Of a kind this build can neither open nor swipe (#438).
            .filter { $0.titleType != .unknownDefaultOpenApi }
    }

    func recordTasteSwipe(_ swipe: TasteSwipe) async throws(APIFailure) -> TasteSwipeResponse {
        let response = try await run { try await TasteControllerAPI.recordTasteSwipe(tasteSwipe: swipe, apiConfiguration: $0) }
        // "Still watching?" sends the same swipe again with a flag: one swipe.
        if swipe.stillWatching == nil { UsageAnalytics.log(.tasteSwipe(swipe.verdict)) }
        return response
    }

    func undoTasteSwipe(providerId: Int64, titleType: TasteControllerAPI.TitleType_undoTasteSwipe)
        async throws(APIFailure) {
        try await runVoid {
            try await TasteControllerAPI.undoTasteSwipe(
                titleType: titleType, providerId: providerId, apiConfiguration: $0)
        }
    }

    func updateTastePreferences(_ preferences: TastePreferences) async throws(APIFailure) {
        try await runVoid {
            try await TasteControllerAPI.updateTastePreferences(tastePreferences: preferences, apiConfiguration: $0)
        }
    }

    /// Finished or skipped: the setup is not offered on sign-in again.
    func finishTasteSetup() async throws(APIFailure) {
        try await runVoid { try await TasteControllerAPI.finishTasteSetup(apiConfiguration: $0) }
    }

    // MARK: - Library

    func library(
        status: WatchlistControllerAPI.Status_listWatchlist? = nil,
        page: Int? = nil,
        size: Int? = nil
    ) async throws(APIFailure) -> [WatchlistItemResponse] {
        try await run {
            try await WatchlistControllerAPI.listWatchlist(status: status, page: page, size: size, apiConfiguration: $0)
        }
    }

    /// Rating, mood and note on the latest viewing of an episode, replaced together.
    func reviewEpisodeWatch(episodeId: Int64, _ review: ReviewWatch) async throws(APIFailure) -> WatchEventResponse {
        try await run {
            try await WatchHistoryControllerAPI.reviewEpisodeWatch(episodeId: episodeId, reviewWatch: review, apiConfiguration: $0)
        }
    }

    /// The same on one entry of the history, whichever viewing it is (#456).
    func reviewWatchEvent(eventId: Int64, _ review: ReviewWatch) async throws(APIFailure) -> WatchEventResponse {
        try await run {
            try await WatchHistoryControllerAPI.reviewWatchEvent(eventId: eventId, reviewWatch: review, apiConfiguration: $0)
        }
    }

    /// The title's main cast in billing order; empty when the provider is down.
    func cast(titleId: Int64) async throws(APIFailure) -> [CastMemberResponse] {
        try await run { try await CastControllerAPI.getCast(titleId: titleId, apiConfiguration: $0) }
    }

    /// The profile's favourite four, in the order the user chose.
    func favourites() async throws(APIFailure) -> [FavouriteTitleResponse] {
        try await run { try await FavouritesControllerAPI.getFavourites(apiConfiguration: $0) }
    }

    /// Replaces the favourites as a whole: at most four titles, each once.
    func setFavourites(_ titleIds: [Int64]) async throws(APIFailure) -> [FavouriteTitleResponse] {
        try await run {
            try await FavouritesControllerAPI.setFavourites(
                setFavourites: SetFavourites(titleIds: titleIds), apiConfiguration: $0)
        }
    }

    // MARK: Custom lists (#256)

    /// The user's lists, most recently changed first. With a title, each says
    /// whether that title is on it.
    func lists(containing titleId: Int64? = nil) async throws(APIFailure) -> [ListSummaryResponse] {
        try await run { try await ListsControllerAPI.getLists(titleId: titleId, apiConfiguration: $0) }
    }

    func list(_ id: Int64) async throws(APIFailure) -> ListDetailResponse {
        try await run { try await ListsControllerAPI.getList(listId: id, apiConfiguration: $0) }
    }

    func createList(name: String, description: String?) async throws(APIFailure) -> ListDetailResponse {
        try await run {
            try await ListsControllerAPI.createList(
                createList: CreateList(description: description, name: name), apiConfiguration: $0)
        }
    }

    /// Name and description; an empty description clears it.
    func updateList(_ id: Int64, name: String, description: String) async throws(APIFailure) -> ListDetailResponse {
        try await run {
            try await ListsControllerAPI.updateList(
                listId: id, updateList: UpdateList(description: description, name: name), apiConfiguration: $0)
        }
    }

    /// Shares the list by link, or takes the link back for good (#295).
    func setListShared(_ id: Int64, shared: Bool) async throws(APIFailure) -> ListDetailResponse {
        try await run {
            try await ListsControllerAPI.updateList(
                listId: id, updateList: UpdateList(shared: shared), apiConfiguration: $0)
        }
    }

    /// Somebody's list, opened from the link they shared.
    func sharedList(token: String) async throws(APIFailure) -> SharedListResponse {
        try await run { try await ListsControllerAPI.getSharedList(token: token, apiConfiguration: $0) }
    }

    func deleteList(_ id: Int64) async throws(APIFailure) {
        try await runVoid { try await ListsControllerAPI.deleteList(listId: id, apiConfiguration: $0) }
    }

    /// Puts a title at the end of a list; a title already on it stays put.
    func addToList(_ listId: Int64, titleId: Int64) async throws(APIFailure) -> ListItemResponse {
        try await run {
            try await ListsControllerAPI.addListItem(
                listId: listId, addListItem: AddListItem(titleId: titleId), apiConfiguration: $0)
        }
    }

    func removeFromList(_ listId: Int64, titleId: Int64) async throws(APIFailure) {
        try await runVoid {
            try await ListsControllerAPI.removeListItem(listId: listId, titleId: titleId, apiConfiguration: $0)
        }
    }

    /// The note on one title of a list; empty clears it.
    func setListNote(_ listId: Int64, titleId: Int64, note: String) async throws(APIFailure) -> ListItemResponse {
        try await run {
            try await ListsControllerAPI.updateListItem(
                listId: listId, titleId: titleId, updateListItem: UpdateListItem(note: note), apiConfiguration: $0)
        }
    }

    /// Every title on the list once, in the new order. Fails with 409 when
    /// another device changed the list meanwhile.
    func reorderList(_ listId: Int64, titleIds: [Int64]) async throws(APIFailure) -> ListDetailResponse {
        try await run {
            try await ListsControllerAPI.reorderList(
                listId: listId, reorderList: ReorderList(titleIds: titleIds), apiConfiguration: $0)
        }
    }

    func addToLibrary(_ request: AddToWatchlist) async throws(APIFailure) -> WatchlistItemResponse {
        try await run {
            try await WatchlistControllerAPI.addToWatchlist(addToWatchlist: request, apiConfiguration: $0)
        }
    }

    func updateLibraryItem(
        itemId: Int64,
        _ update: UpdateWatchlistItem
    ) async throws(APIFailure) -> WatchlistItemResponse {
        try await run {
            try await WatchlistControllerAPI.updateWatchlistItem(
                itemId: itemId, updateWatchlistItem: update, apiConfiguration: $0
            )
        }
    }

    func removeFromLibrary(itemId: Int64) async throws(APIFailure) {
        try await runVoid {
            try await WatchlistControllerAPI.removeFromWatchlist(itemId: itemId, apiConfiguration: $0)
        }
    }

    /// Every season of a series with the caller's watched state already folded
    /// in — one call, because an episode list without its ticks is not a screen
    /// anyone wants.
    func seasons(titleId: Int64) async throws(APIFailure) -> SeasonsResponse {
        try await run { try await TitleControllerAPI.getSeasons(titleId: titleId, apiConfiguration: $0) }
    }

    func progress(titleId: Int64) async throws(APIFailure) -> TitleProgress {
        try await run { try await WatchlistControllerAPI.getTitleProgress(titleId: titleId, apiConfiguration: $0) }
    }

    // MARK: - History

    /// - Parameter watchedAt: when the user watched it, defaulting to now.
    ///   Passed explicitly by the offline replay, which must record the moment
    ///   the user actually watched rather than the moment the train reached
    ///   signal.
    /// - Parameter clientRef: names this viewing to the server, so a send whose
    ///   reply was lost and the retry that follows it are one viewing rather
    ///   than a viewing and a rewatch.
    func markEpisodeWatched(
        episodeId: Int64,
        watchedAt: Date? = nil,
        clientRef: String? = nil
    ) async throws(APIFailure) -> WatchEventResponse {
        try await run {
            try await WatchHistoryControllerAPI.logEpisodeWatched(
                // Alphabetical, because the generator declares them that way
                // and Swift requires named arguments in declaration order --
                // it will not reorder them for you the way Kotlin does.
                logEpisodeWatched: LogEpisodeWatched(
                    clientRef: clientRef,
                    episodeId: episodeId,
                    watchedAt: watchedAt
                ),
                apiConfiguration: $0
            )
        }
    }

    /// Records a film as watched, on a date the caller chooses.
    ///
    /// A film has no episode to mark, so this is the only way one reaches the
    /// history -- including a viewing that happened last month, which is what
    /// makes the detail screen the place to log something the history has never
    /// seen.
    ///
    /// - Parameter clientRef: as on ``markEpisodeWatched(episodeId:watchedAt:clientRef:)``.
    ///   It matters more here: without it, a reply lost on a train becomes a
    ///   film the user watched twice.
    func logFilmWatched(
        titleId: Int64,
        watchedAt: Date? = nil,
        clientRef: String? = nil
    ) async throws(APIFailure) -> WatchEventResponse {
        try await run {
            try await WatchHistoryControllerAPI.logMovieWatched(
                logMovieWatched: LogMovieWatched(
                    clientRef: clientRef,
                    titleId: titleId,
                    watchedAt: watchedAt
                ),
                apiConfiguration: $0
            )
        }
    }

    /// The start of the day this moment falls in, in UTC.
    ///
    /// The time zone is the user's, because the day meant is the one they are
    /// reading off their own screen; the time of day is then discarded.
    /// Internal rather than private so the zone arithmetic can be tested
    /// directly: the case that matters is a user far enough east that their
    /// local day and the UTC one disagree. `nonisolated` is said explicitly
    /// rather than relied upon -- it takes only values and touches nothing on
    /// the actor, and saying so keeps it callable from a test without an await.
    nonisolated static func asDayInUTC(_ date: Date, calendar: Calendar = .current) -> Date {
        let day = calendar.gregorian.dateComponents([.year, .month, .day], from: date)
        return Calendar.server.date(from: day) ?? date
    }

    /// Marks everything up to and including one episode.
    ///
    /// One request rather than one per episode, and idempotent on the server,
    /// so a mis-tap cannot turn a season into rewatches.
    ///
    /// - Parameter watchedAt: when it was marked; when it arrives, if nil.
    func markWatchedUpTo(episodeId: Int64, watchedAt: Date? = nil) async throws(APIFailure) -> BulkMarkResponse {
        try await run {
            try await WatchHistoryControllerAPI.markWatchedUpTo(
                markWatchedUpTo: MarkWatchedUpTo(episodeId: episodeId, watchedAt: watchedAt),
                apiConfiguration: $0
            )
        }
    }

    /// Marks every aired episode of one season, and no other season.
    ///
    /// Idempotent on the server like `markWatchedUpTo`, so finishing a
    /// half-watched season adds no rewatches.
    ///
    /// - Parameter watchedAt: as for `markWatchedUpTo`.
    func markSeasonWatched(
        titleId: Int64, seasonNumber: Int, watchedAt: Date? = nil
    ) async throws(APIFailure) -> BulkMarkResponse {
        try await run {
            try await WatchHistoryControllerAPI.markSeasonWatched(
                markSeasonWatched: MarkSeasonWatched(
                    seasonNumber: seasonNumber, titleId: titleId, watchedAt: watchedAt),
                apiConfiguration: $0
            )
        }
    }

    /// Removes an episode from the watched history entirely.
    ///
    /// Idempotent server-side, so a retry after a dropped response is safe.
    /// - Parameter undo: whether this takes back a mark made by mistake.
    func unmarkEpisode(episodeId: Int64, undo: Bool = false) async throws(APIFailure) {
        try await runVoid {
            try await WatchHistoryControllerAPI.unmarkEpisode(episodeId: episodeId, undo: undo, apiConfiguration: $0)
        }
    }

    /// Deletes one history entry, leaving other rewatches of it intact.
    func deleteWatchEvent(eventId: Int64) async throws(APIFailure) {
        try await runVoid {
            try await WatchHistoryControllerAPI.deleteWatchEvent(eventId: eventId, apiConfiguration: $0)
        }
    }

    /// Last calendar month in one card (#257).
    func monthlyWrap() async throws(APIFailure) -> MonthlyWrapResponse {
        try await run { try await WatchHistoryControllerAPI.getMonthlyWrap(apiConfiguration: $0) }
    }

    /// The most series the server puts on Up Next (#512).
    static let upNextLimit = 50

    /// The next unwatched episode of every series in progress.
    func upNext(limit: Int = WatchGuruClient.upNextLimit) async throws(APIFailure) -> [UpNextResponse] {
        try await run { try await WatchHistoryControllerAPI.getUpNext(limit: limit, apiConfiguration: $0) }
    }

    /// Episodes of the series in the library airing between two days, both
    /// inclusive, in calendar order. Sent as UTC midnights, like `history`,
    /// so the day that arrives is the day meant.
    func comingUp(from: Date, to: Date) async throws(APIFailure) -> [ComingUpResponse] {
        try await run {
            try await WatchHistoryControllerAPI.getComingUp(
                from: Self.asDayInUTC(from),
                to: Self.asDayInUTC(to),
                apiConfiguration: $0
            )
        }
    }

    /// One page of viewing history, newest first.
    ///
    /// Dates rather than instants for the bounds, and both inclusive: a person
    /// filtering their history thinks in days, and the server turns the upper
    /// bound into the end of that day in their own zone.
    /// - Parameters:
    ///   - from: the first day to include, in the user's own calendar.
    ///   - to: the last day, inclusive. The server turns it into the instant
    ///     that ends that day in the user's zone.
    ///
    ///   Both are sent as the start of that day in UTC rather than as the
    ///   moment the picker produced. The generated client has no way to send a
    ///   bare date -- it maps `format: date` onto `Date` and serialises the lot
    ///   -- and the server reads the instant's UTC date, so the day that
    ///   arrives is the day the user tapped rather than the one their local
    ///   midnight happens to fall on in UTC.
    func history(
        after: WatchEventResponse? = nil,
        size: Int = 50,
        from: Date? = nil,
        to: Date? = nil,
        type: WatchHistoryControllerAPI.ModelType_getHistory? = nil,
        serviceId: Int64? = nil,
        query: String? = nil
    ) async throws(APIFailure) -> [WatchEventResponse] {
        let trimmed = query?.trimmingCharacters(in: .whitespacesAndNewlines)
        return try await run {
            try await WatchHistoryControllerAPI.getHistory(
                size: size,
                from: from.map { Self.asDayInUTC($0) },
                to: to.map { Self.asDayInUTC($0) },
                type: type,
                serviceId: serviceId,
                query: (trimmed?.isEmpty ?? true) ? nil : trimmed,
                beforeId: after?.id,
                beforeAt: after?.watchedAt,
                apiConfiguration: $0)
        }
    }

    /// Corrects one entry: when it was watched, or where.
    ///
    /// Nil leaves a field alone rather than clearing it, which is what lets a
    /// screen send only the thing the user actually changed.
    func updateWatchEvent(
        eventId: Int64,
        watchedAt: Date? = nil,
        serviceId: Int64? = nil
    ) async throws(APIFailure) -> WatchEventResponse {
        let request = UpdateWatchEvent(streamingServiceId: serviceId, watchedAt: watchedAt)
        return try await run {
            try await WatchHistoryControllerAPI.updateWatchEvent(
                eventId: eventId, updateWatchEvent: request, apiConfiguration: $0)
        }
    }

    /// The services to offer in a picker (#537): the ones carried in the
    /// user's country, most popular there first, without add-on channels and
    /// ad tiers, then the connections (Plex, Jellyfin, Emby, Trakt).
    ///
    /// A server from before #537 does not have that list and answers "not
    /// found"; then every service it knows is the answer, as it was before,
    /// so a build from `dev` still works against the live server until the
    /// backend is deployed.
    ///
    /// `withHistory` adds every service the user's own viewings have.
    func streamingServices(withHistory: Bool = false) async throws(APIFailure) -> [StreamingServiceResponse] {
        do {
            return try await run {
                try await StreamingControllerAPI.listMyStreamingServices(
                    withHistory: withHistory, apiConfiguration: $0)
            }
        } catch .notFound {
            return try await everyStreamingService()
        }
    }

    /// Every service the server knows, in no useful order: for the names of
    /// services the user chose that their country's list no longer has.
    func everyStreamingService() async throws(APIFailure) -> [StreamingServiceResponse] {
        try await run {
            try await StreamingControllerAPI.listStreamingServices(apiConfiguration: $0)
        }
    }

    /// - Parameter period: which slice of the history every figure is about.
    ///   Streaks are always whole-history, whatever this says.
    func stats(
        months: Int = 12,
        period: WatchHistoryControllerAPI.Period_getStats = .allTime
    ) async throws(APIFailure) -> WatchStats {
        let stats = try await run {
            try await WatchHistoryControllerAPI.getStats(
                months: months, period: period, apiConfiguration: $0)
        }
        // All time, every status: the size of the library, as Android reads it.
        if period == .allTime {
            UsageAnalytics.setLibrarySize(Int(stats.byStatus.values.reduce(0, +)))
        }
        return stats
    }

    // MARK: - Export

    /// The account's data as a ZIP of CSV files (#329), saved in Caches under
    /// the name the server gives it. 429 when one was made minutes ago.
    func exportMyData() async throws(APIFailure) -> URL {
        try await run { try await ExportControllerAPI.exportMyData(apiConfiguration: $0) }
    }

    // MARK: - Media servers

    /// Whether a media server is connected, and what it has sent lately.
    func mediaServerStatus(service: String) async throws(APIFailure) -> MediaServerStatusResponse {
        let status = try await run {
            try await MediaServerControllerAPI.getMediaServerStatus(
                service: service, apiConfiguration: $0)
        }
        if let counted = UsageAnalytics.Service(slug: service) {
            UsageAnalytics.noteConnection(counted, connected: status.connected)
        }
        return status
    }

    /// Connects, or reconnects, a media server.
    ///
    /// The webhook URL comes back once and is never recoverable: the server
    /// keeps only a hash of it. Calling this again issues a new URL and
    /// retires the previous one, which is also the way out if somebody pasted
    /// theirs where they should not have.
    ///
    /// - Parameter accountName: whose viewing counts. Required by Jellyfin and
    ///   Emby, whose webhooks fire for everybody on the server; optional for
    ///   Plex, which says whose account played something.
    func connectMediaServer(
        service: String,
        accountName: String?
    ) async throws(APIFailure) -> MediaServerConnectionResponse {
        let trimmed = accountName?.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = ConnectMediaServer(accountName: (trimmed?.isEmpty ?? true) ? nil : trimmed)
        let response = try await run {
            try await MediaServerControllerAPI.connectMediaServer(
                service: service, connectMediaServer: request, apiConfiguration: $0)
        }
        if let counted = UsageAnalytics.Service(slug: service) {
            UsageAnalytics.log(.serviceConnected(counted))
            UsageAnalytics.noteConnection(counted, connected: true)
        }
        return response
    }

    func disconnectMediaServer(service: String) async throws(APIFailure) {
        try await runVoid {
            try await MediaServerControllerAPI.disconnectMediaServer(
                service: service, apiConfiguration: $0)
        }
        if let counted = UsageAnalytics.Service(slug: service) {
            UsageAnalytics.log(.serviceDisconnected(counted))
            UsageAnalytics.noteConnection(counted, connected: false)
        }
    }

    // MARK: - Trakt

    /// Whether Trakt is connected, and what its last few syncs did.
    func traktStatus() async throws(APIFailure) -> TraktStatusResponse {
        let status = try await run { try await TraktControllerAPI.getTraktStatus(apiConfiguration: $0) }
        UsageAnalytics.noteConnection(.trakt, connected: status.connected)
        return status
    }

    /// Starts an authorisation and returns where to send the user.
    ///
    /// Nothing is connected until the browser hands the result back and
    /// ``completeTrakt(code:state:)`` succeeds.
    func authorizeTrakt() async throws(APIFailure) -> TraktAuthorizationResponse {
        try await run { try await TraktControllerAPI.authorizeTrakt(apiConfiguration: $0) }
    }

    /// Finishes an authorisation with what Trakt handed back.
    ///
    /// Sent with this app's session, which is the point: the server connects
    /// Trakt only for the account that started the flow.
    func completeTrakt(code: String, state: String) async throws(APIFailure) -> TraktStatusResponse {
        let status = try await run {
            try await TraktControllerAPI.completeTrakt(
                completeTrakt: CompleteTrakt(code: code, state: state),
                apiConfiguration: $0
            )
        }
        if status.connected { UsageAnalytics.log(.serviceConnected(.trakt)) }
        UsageAnalytics.noteConnection(.trakt, connected: status.connected)
        return status
    }

    /// Reads everything watched since the last sync, now.
    func syncTrakt() async throws(APIFailure) -> SyncResultResponse {
        let result = try await run { try await TraktControllerAPI.syncTrakt(apiConfiguration: $0) }
        UsageAnalytics.log(.syncRun(.trakt, kind: .now, result: result))
        return result
    }

    /// Turns two-way Watchlist sync with Trakt on or off (#305). Turning it
    /// on starts the first sync on the server in the background; the status
    /// that comes back says it is running.
    func setTraktWatchlistSync(enabled: Bool) async throws(APIFailure) -> TraktStatusResponse {
        try await run {
            try await TraktControllerAPI.setTraktWatchlistSync(
                setWatchlistSync: SetWatchlistSync(enabled: enabled), apiConfiguration: $0)
        }
    }

    func disconnectTrakt() async throws(APIFailure) {
        try await runVoid { try await TraktControllerAPI.disconnectTrakt(apiConfiguration: $0) }
        UsageAnalytics.log(.serviceDisconnected(.trakt))
        UsageAnalytics.noteConnection(.trakt, connected: false)
    }

    // MARK: - Plex sign-in

    /// Whether a Plex account is signed in, and what its last few syncs did.
    func plexAccountStatus() async throws(APIFailure) -> PlexAccountStatusResponse {
        let status = try await run { try await PlexAccountControllerAPI.getPlexAccountStatus(apiConfiguration: $0) }
        UsageAnalytics.noteConnection(.plexAccount, connected: status.connected)
        return status
    }

    /// Starts a Plex sign-in and returns where to approve it.
    func authorizePlexAccount() async throws(APIFailure) -> PlexAuthorizationResponse {
        try await run { try await PlexAccountControllerAPI.authorizePlexAccount(apiConfiguration: $0) }
    }

    /// Finishes a Plex sign-in if the user approved it; `connected` is false
    /// while they have not.
    func completePlexAccount(state: String, pinId: Int64, code: String)
        async throws(APIFailure) -> PlexAccountStatusResponse {
        let status = try await run {
            try await PlexAccountControllerAPI.completePlexAccount(
                completePlex: CompletePlex(code: code, pinId: pinId, state: state),
                apiConfiguration: $0
            )
        }
        // Not yet approved comes back as not connected: nothing to count.
        if status.connected { UsageAnalytics.log(.serviceConnected(.plexAccount)) }
        UsageAnalytics.noteConnection(.plexAccount, connected: status.connected)
        return status
    }

    func syncPlexAccount() async throws(APIFailure) -> SyncResultResponse {
        let result = try await run { try await PlexAccountControllerAPI.syncPlexAccount(apiConfiguration: $0) }
        UsageAnalytics.log(.syncRun(.plexAccount, kind: .now, result: result))
        return result
    }

    /// Turns two-way Watchlist sync with the Plex account's Watchlist on or
    /// off (#307). Turning it on starts the first sync on the server in the
    /// background; the status that comes back says it is running.
    func setPlexWatchlistSync(enabled: Bool) async throws(APIFailure) -> PlexAccountStatusResponse {
        try await run {
            try await PlexAccountControllerAPI.setPlexWatchlistSync(
                setWatchlistSync: SetWatchlistSync(enabled: enabled), apiConfiguration: $0)
        }
    }

    /// Reads the whole Plex history again, in the background (#187).
    func fullSyncPlexAccount() async throws(APIFailure) -> SyncResultResponse {
        let result = try await run { try await PlexAccountControllerAPI.fullSyncPlexAccount(apiConfiguration: $0) }
        UsageAnalytics.log(.syncRun(.plexAccount, kind: .full, result: result))
        return result
    }

    func disconnectPlexAccount() async throws(APIFailure) {
        try await runVoid { try await PlexAccountControllerAPI.disconnectPlexAccount(apiConfiguration: $0) }
        UsageAnalytics.log(.serviceDisconnected(.plexAccount))
        UsageAnalytics.noteConnection(.plexAccount, connected: false)
    }

    // MARK: - Import

    /// Says what a file would do, without doing any of it.
    ///
    /// The whole file travels as text rather than as an upload: it is a CSV of
    /// a few hundred kilobytes, and a multipart body would buy nothing but a
    /// second content type to get wrong.
    ///
    /// With `stepwise`, a file too big for one request comes back with a
    /// `continuation` and no rows; `continueImportPreview` fetches the rest.
    ///
    /// The file's name goes along: Letterboxd's watchlist.csv has the columns
    /// of its watched.csv, and only the name tells them apart.
    func previewImport(file: ImportFile.Contents, fileName: String?, stepwise: Bool = false)
        async throws(APIFailure) -> ImportPreviewResponse {
        let request: PreviewImport
        switch file {
        case .text(let text):
            request = PreviewImport(content: text, fileName: fileName, paged: stepwise, stepwise: stepwise)
        case .zip(let data):
            request = PreviewImport(
                contentBase64: data.base64EncodedString(), fileName: fileName, paged: stepwise, stepwise: stepwise)
        }
        return try await run {
            try await ImportControllerAPI.previewImport(previewImport: request, apiConfiguration: $0)
        }
    }

    /// Matches the next batch of a file the server is holding from a preview.
    ///
    /// Waits when the server is busy: giving up would cost the batches already
    /// matched.
    func continueImportPreview(continuation: String) async throws(APIFailure) -> ImportPreviewResponse {
        try await run { configuration in
            try await RetryAfter.whenNotBusy {
                try await ImportControllerAPI.continueImportPreview(
                    continuation: continuation, apiConfiguration: configuration)
            }
        }
    }

    /// A finished preview with every row of the file.
    ///
    /// A long one comes with its first rows only, and the server hands out the
    /// rest a page at a time: in one answer they would be several megabytes
    /// (#520).
    func withAllRows(_ preview: ImportPreviewResponse) async throws(APIFailure) -> ImportPreviewResponse {
        guard let continuation = preview.continuation, let total = preview.totalRows else { return preview }
        var whole = preview
        while whole.rows.count < total {
            let page = try await self.page(of: continuation, from: whole.rows.count)
            // Never the same question for ever.
            guard !page.rows.isEmpty else { throw .unexpected(status: nil, message: "a page without rows") } // not copy
            whole.rows += page.rows
        }
        whole.continuation = nil
        return whole
    }

    /// One page, asked for up to three times: a lost answer must not cost the
    /// whole file.
    private func page(of continuation: String, from: Int) async throws(APIFailure) -> ImportRowsResponse {
        var lost = 0
        while true {
            do {
                return try await run { configuration in
                    try await RetryAfter.whenNotBusy {
                        try await ImportControllerAPI.getImportPreviewRows(
                            continuation: continuation, from: from, apiConfiguration: configuration)
                    }
                }
            } catch {
                lost += 1
                guard error.unanswered, lost < 3 else { throw error }
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled else { throw error }
            }
        }
    }

    /// Writes the rows the user accepted, and nothing else.
    func commitImport(rows: [ImportSelection]) async throws(APIFailure) -> ImportResultResponse {
        try await run {
            try await ImportControllerAPI.commitImport(
                commitImport: CommitImport(rows: rows), apiConfiguration: $0)
        }
    }

    // MARK: - Notifications

    /// Registers this install for push, or refreshes a token already known.
    ///
    /// Safe to repeat, because the server treats a token it has already seen as
    /// the same device. That is what lets the app send this on every launch
    /// without first working out whether APNs changed anything -- which it does
    /// not say.
    ///
    /// The device's time zone rides along: this is the only call that knows it,
    /// and without it the backend's quiet hours would be Greenwich's for
    /// everybody.
    func registerDevice(token: String) async throws(APIFailure) {
        try await runVoid {
            try await NotificationControllerAPI.registerDevice(
                registerDevice: RegisterDevice(
                    platform: .ios,
                    timeZone: TimeZone.current.identifier,
                    token: token
                ),
                apiConfiguration: $0
            )
        }
    }

    /// Forgets one device, so the next user of this phone is not notified about
    /// the last one's series.
    func unregisterDevice(token: String) async throws(APIFailure) {
        try await runVoid {
            try await NotificationControllerAPI.unregisterDevice(token: token, apiConfiguration: $0)
        }
    }

    func notificationSettings() async throws(APIFailure) -> NotificationSettingsResponse {
        try await run {
            try await NotificationControllerAPI.getNotificationSettings(apiConfiguration: $0)
        }
    }

    /// The global switch. Off here beats any per-series setting.
    func setNotificationsEnabled(
        _ enabled: Bool
    ) async throws(APIFailure) -> NotificationSettingsResponse {
        let settings = try await run {
            try await NotificationControllerAPI.updateNotificationSettings(
                updateNotificationSettings: UpdateNotificationSettings(enabled: enabled),
                apiConfiguration: $0
            )
        }
        UsageAnalytics.log(.settingsChanged(.notifications))
        return settings
    }

    /// Whether one series may produce new-episode notifications.
    ///
    /// Answers with the whole settings object rather than the one series, so a
    /// screen showing both switches cannot end up with a stale global one.
    func setSeriesNotification(
        titleId: Int64,
        newEpisodes: Bool
    ) async throws(APIFailure) -> NotificationSettingsResponse {
        let settings = try await run {
            try await NotificationControllerAPI.updateSeriesNotification(
                titleId: titleId,
                updateSeriesNotification: UpdateSeriesNotification(newEpisodes: newEpisodes),
                apiConfiguration: $0
            )
        }
        UsageAnalytics.log(.settingsChanged(.notifications))
        return settings
    }

    // MARK: - Friends (#90)

    /// The last answer of GET /social/me and when it came, for screens that
    /// only need to know whether the caller is in Friends (#184).
    private var socialStatusMemo: (status: SocialStatusResponse, at: ContinuousClock.Instant)?

    /// Moves on every forget. The actor is re-entrant, so a read that was
    /// already on its way when the profile changed or the user signed out
    /// must not put its older answer back.
    private var socialStatusEpoch = 0

    /// Asks the server, always. Every answer refreshes the remembered one.
    func socialStatus() async throws(APIFailure) -> SocialStatusResponse {
        let epoch = socialStatusEpoch
        let status = try await run { try await SocialControllerAPI.getSocialStatus(apiConfiguration: $0) }
        UsageAnalytics.set(.friends, UsageAnalytics.Bucket.count(status.profile?.following ?? 0))
        if epoch == socialStatusEpoch {
            socialStatusMemo = (status, ContinuousClock.now)
        }
        return status
    }

    /// The remembered status while it is younger than `maxAge`, else a fresh
    /// one. For the title screen and the like, which open often and only need
    /// the caller's own handle and visibility; the Friends tab and the badge
    /// keep asking every time. `ContinuousClock` counts time asleep too.
    func recentSocialStatus(maxAge: Duration = .seconds(300)) async throws(APIFailure) -> SocialStatusResponse {
        if let memo = socialStatusMemo, ContinuousClock.now - memo.at < maxAge {
            return memo.status
        }
        return try await socialStatus()
    }

    /// Drops the remembered status: after a change to the profile, a refused
    /// Friends action, and when the session ends.
    func forgetSocialStatus() {
        socialStatusMemo = nil
        socialStatusEpoch += 1
    }

    /// A refused Friends action may mean the remembered status is out of
    /// date (banned, Friends switched off, profile hidden elsewhere), so the
    /// next title screen asks again. Not for a dropped connection.
    private func forgetIfRefused(_ failure: APIFailure) {
        if case .unexpected(let status, _) = failure, let status, (400..<500).contains(status) {
            forgetSocialStatus()
        }
    }

    func saveSocialProfile(
        handle: String,
        name: String,
        visibility: WatchGuruAPI.Visibility,
        acceptedGuidelinesVersion: Int?,
        shareWatching: Bool,
        webProfile: Bool
    ) async throws(APIFailure) -> OwnSocialProfileResponse {
        let request = SaveSocialProfile(
            acceptedGuidelinesVersion: acceptedGuidelinesVersion,
            handle: handle,
            name: name,
            shareWatching: shareWatching,
            visibility: visibility,
            webProfile: webProfile
        )
        defer { forgetSocialStatus() }
        return try await run {
            try await SocialControllerAPI.saveSocialProfile(saveSocialProfile: request, apiConfiguration: $0)
        }
    }

    func leaveSocial() async throws(APIFailure) {
        // Also when it fails: whether it got through is not known.
        defer { forgetSocialStatus() }
        try await runVoid { try await SocialControllerAPI.deleteSocialProfile(apiConfiguration: $0) }
    }

    func searchPeople(_ query: String) async throws(APIFailure) -> [SocialUserResponse] {
        try await run { try await SocialControllerAPI.searchSocialUsers(query: query, apiConfiguration: $0) }
    }

    /// Whether a handle being typed could be the caller's.
    func checkHandle(_ handle: String) async throws(APIFailure) -> HandleCheckResponse.Result {
        try await run { try await SocialControllerAPI.checkSocialHandle(handle: handle, apiConfiguration: $0) }.result
    }

    func socialProfile(handle: String) async throws(APIFailure) -> SocialProfileResponse {
        try await run { try await SocialControllerAPI.getSocialProfile(handle: handle, apiConfiguration: $0) }
    }

    /// `query` narrows the list as people search matches; nil for all of it.
    func followers(handle: String, page: Int, query: String? = nil) async throws(APIFailure) -> [SocialUserResponse] {
        try await run {
            try await SocialControllerAPI.listSocialFollowers(handle: handle, page: page, q: query, apiConfiguration: $0)
        }
    }

    /// `query` narrows the list as people search matches; nil for all of it.
    func following(handle: String, page: Int, query: String? = nil) async throws(APIFailure) -> [SocialUserResponse] {
        try await run {
            try await SocialControllerAPI.listSocialFollowing(handle: handle, page: page, q: query, apiConfiguration: $0)
        }
    }

    func follow(handle: String) async throws(APIFailure) -> FollowState {
        let state = try await run {
            try await SocialControllerAPI.followUser(handle: handle, apiConfiguration: $0)
        }.followState
        UsageAnalytics.log(.userFollowed)
        return state
    }

    func unfollow(handle: String) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.unfollowUser(handle: handle, apiConfiguration: $0) }
    }

    func removeFollower(handle: String) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.removeFollower(handle: handle, apiConfiguration: $0) }
    }

    /// Likes a feed entry by its id, or takes the like back.
    func setLiked(viewingId: Int64, _ liked: Bool) async throws(APIFailure) -> LikesResponse {
        if liked {
            try await run { try await SocialControllerAPI.likeViewing(viewingId: viewingId, apiConfiguration: $0) }
        } else {
            try await run { try await SocialControllerAPI.unlikeViewing(viewingId: viewingId, apiConfiguration: $0) }
        }
    }

    func socialFeed(cursor: String?) async throws(APIFailure) -> FeedPageResponse {
        try await run { try await SocialControllerAPI.getSocialFeed(cursor: cursor, apiConfiguration: $0) }
    }

    func socialWatching(handle: String, cursor: String?) async throws(APIFailure) -> FeedPageResponse {
        try await run {
            try await SocialControllerAPI.getSocialWatching(handle: handle, cursor: cursor, apiConfiguration: $0)
        }
    }

    /// Likes on the caller's own viewings, newest first, 20 a page (#186).
    func likes(page: Int) async throws(APIFailure) -> [LikeActivityResponse] {
        try await run { try await SocialControllerAPI.listLikes(page: page, apiConfiguration: $0) }
    }

    /// Clears the likes badge up to `through`, the newest like shown.
    func likesSeen(through: Date) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.markLikesSeen(through: through, apiConfiguration: $0) }
    }

    /// Who likes one of the caller's own viewings, the whole binge.
    func likers(viewingId: Int64) async throws(APIFailure) -> [SocialUserResponse] {
        try await run { try await SocialControllerAPI.listViewingLikers(viewingId: viewingId, apiConfiguration: $0) }
    }

    func followRequests(page: Int) async throws(APIFailure) -> [SocialUserResponse] {
        try await run { try await SocialControllerAPI.listFollowRequests(page: page, apiConfiguration: $0) }
    }

    func acceptFollowRequest(handle: String) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.acceptFollowRequest(handle: handle, apiConfiguration: $0) }
    }

    func declineFollowRequest(handle: String) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.declineFollowRequest(handle: handle, apiConfiguration: $0) }
    }

    func blockedPeople(page: Int) async throws(APIFailure) -> [SocialUserResponse] {
        try await run { try await SocialControllerAPI.listBlockedUsers(page: page, apiConfiguration: $0) }
    }

    func block(handle: String) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.blockUser(handle: handle, apiConfiguration: $0) }
    }

    func unblock(handle: String) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.unblockUser(handle: handle, apiConfiguration: $0) }
    }

    func report(handle: String, reason: ReportReason, note: String?) async throws(APIFailure) {
        let trimmed = note?.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = ReportUser(note: trimmed?.isEmpty == false ? trimmed : nil, reason: reason)
        try await runVoid {
            try await SocialControllerAPI.reportUser(handle: handle, reportUser: request, apiConfiguration: $0)
        }
    }

    func recommend(to handles: [String], titleId: Int64, note: String?) async throws(APIFailure) {
        let trimmed = note?.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = Recommend(note: trimmed?.isEmpty == false ? trimmed : nil, titleId: titleId, to: handles)
        do throws(APIFailure) {
            try await runVoid { try await SocialControllerAPI.recommendTitle(recommend: request, apiConfiguration: $0) }
        } catch {
            forgetIfRefused(error)
            throw error
        }
        UsageAnalytics.log(.recommendationSent)
    }

    func recommendations(page: Int) async throws(APIFailure) -> [RecommendationResponse] {
        try await run { try await SocialControllerAPI.listRecommendations(page: page, apiConfiguration: $0) }
    }

    /// Marks as seen everything up to `throughId`, the newest one shown.
    func recommendationsSeen(throughId: Int64) async throws(APIFailure) {
        try await runVoid {
            try await SocialControllerAPI.markRecommendationsSeen(through: throughId, apiConfiguration: $0)
        }
    }

    func dismissRecommendation(id: Int64) async throws(APIFailure) {
        try await runVoid { try await SocialControllerAPI.dismissRecommendation(id: id, apiConfiguration: $0) }
    }

    func reportRecommendation(id: Int64, reason: ReportReason, note: String?) async throws(APIFailure) {
        let trimmed = note?.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = ReportUser(note: trimmed?.isEmpty == false ? trimmed : nil, reason: reason)
        try await runVoid {
            try await SocialControllerAPI.reportRecommendation(id: id, reportUser: request, apiConfiguration: $0)
        }
    }

    // MARK: - Quizzes (#90)

    /// People the caller follows who watched a title; empty outside Friends.
    func titleWatchers(titleId: Int64) async throws(APIFailure) -> TitleWatchersResponse {
        try await run { try await SocialControllerAPI.getTitleWatchers(titleId: titleId, apiConfiguration: $0) }
    }

    func quizzes(
        titleId: Int64?,
        page: Int,
        sort: QuizControllerAPI.Sort_listQuizzes? = nil,
        difficulty: QuizLevel? = nil
    ) async throws(APIFailure) -> [QuizSummaryResponse] {
        try await run {
            try await QuizControllerAPI.listQuizzes(
                titleId: titleId, page: page, sort: sort,
                difficulty: difficulty.flatMap { QuizControllerAPI.Difficulty_listQuizzes(rawValue: $0.rawValue) },
                apiConfiguration: $0
            )
        }
    }

    func quiz(id: Int64) async throws(APIFailure) -> QuizResponse {
        try await run { try await QuizControllerAPI.getQuiz(id: id, apiConfiguration: $0) }
    }

    func answerQuiz(id: Int64, answers: [Int]) async throws(APIFailure) -> QuizResultResponse {
        let result = try await run {
            try await QuizControllerAPI.answerQuiz(id: id, answerQuiz: AnswerQuiz(answers: answers), apiConfiguration: $0)
        }
        UsageAnalytics.log(.quizCompleted)
        return result
    }

    func createQuiz(
        titleId: Int64,
        questions: [QuizQuestion],
        difficulty: QuizLevel,
        upToSeason: Int?
    ) async throws(APIFailure) -> QuizResponse {
        let request = CreateQuiz(
            difficulty: CreateQuiz.Difficulty(rawValue: difficulty.rawValue),
            questions: questions, titleId: titleId, upToSeason: upToSeason
        )
        let quiz: QuizResponse
        do throws(APIFailure) {
            quiz = try await run {
                try await QuizControllerAPI.createQuiz(createQuiz: request, apiConfiguration: $0)
            }
        } catch {
            forgetIfRefused(error)
            throw error
        }
        UsageAnalytics.log(.quizPublished)
        return quiz
    }

    /// Changes one of the caller's own quizzes (#151).
    func updateQuiz(
        id: Int64,
        questions: [QuizQuestion],
        difficulty: QuizLevel,
        upToSeason: Int?
    ) async throws(APIFailure) -> QuizResponse {
        let request = UpdateQuiz(
            difficulty: UpdateQuiz.Difficulty(rawValue: difficulty.rawValue),
            questions: questions, upToSeason: upToSeason
        )
        return try await run { try await QuizControllerAPI.updateQuiz(id: id, updateQuiz: request, apiConfiguration: $0) }
    }

    /// Rates a quiz the caller took: stars, how hard it felt, or both (#151).
    func rateQuiz(id: Int64, stars: Int?, difficulty: QuizLevel?) async throws(APIFailure) -> QuizSummaryResponse {
        let request = RateQuiz(difficulty: difficulty.flatMap { RateQuiz.Difficulty(rawValue: $0.rawValue) }, stars: stars)
        return try await run { try await QuizControllerAPI.rateQuiz(id: id, rateQuiz: request, apiConfiguration: $0) }
    }

    /// Flags a quiz, or one question of it (#151).
    func flagQuiz(id: Int64, questionId: Int64?, reason: FlagQuiz.Reason, note: String?) async throws(APIFailure) {
        let trimmed = note?.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = FlagQuiz(note: trimmed?.isEmpty == false ? trimmed : nil, questionId: questionId, reason: reason)
        try await runVoid { try await QuizControllerAPI.flagQuiz(id: id, flagQuiz: request, apiConfiguration: $0) }
    }

    func deleteQuiz(id: Int64) async throws(APIFailure) {
        try await runVoid { try await QuizControllerAPI.deleteQuiz(id: id, apiConfiguration: $0) }
    }

    func reportQuiz(id: Int64, reason: ReportReason, note: String?) async throws(APIFailure) {
        let trimmed = note?.trimmingCharacters(in: .whitespacesAndNewlines)
        let request = ReportUser(note: trimmed?.isEmpty == false ? trimmed : nil, reason: reason)
        try await runVoid { try await QuizControllerAPI.reportQuiz(id: id, reportUser: request, apiConfiguration: $0) }
    }

    // MARK: - Failure mapping

    /// Runs one call, renewing the session once if the API says the access
    /// token is no longer good.
    ///
    /// Acting on the server's 401 rather than on this device's clock is
    /// deliberate: the server decides when a token is dead, and a device with a
    /// wrong clock would otherwise renew constantly or never.
    private func run<T: Sendable>(
        _ operation: (WatchGuruAPIAPIConfiguration) async throws -> T
    ) async throws(APIFailure) -> T {
        let sent = tokens.tokens()?.accessToken
        do {
            return try await attempt(operation)
        } catch let failure {
            if let reported = await recover(from: failure, sent: sent) { throw reported }
            return try await attempt(operation)
        }
    }

    private func runVoid(
        _ operation: (WatchGuruAPIAPIConfiguration) async throws -> Void
    ) async throws(APIFailure) {
        let sent = tokens.tokens()?.accessToken
        do {
            try await attempt(operation)
        } catch let failure {
            if let reported = await recover(from: failure, sent: sent) { throw reported }
            try await attempt(operation)
        }
    }

    /// `T: Sendable` because this actor awaits a nonisolated closure and then
    /// returns its result across the isolation boundary. Every generated model
    /// is declared `Sendable`, so this constrains nothing in practice.
    @discardableResult
    private func attempt<T: Sendable>(
        _ operation: (WatchGuruAPIAPIConfiguration) async throws -> T
    ) async throws(APIFailure) -> T {
        applyAuthorization()
        do {
            return try await operation(configuration)
        } catch let error as ErrorResponse {
            WatchGuruClient.reportIfUnexpected(error)
            throw WatchGuruClient.failure(for: error)
        } catch let error as URLError {
            throw WatchGuruClient.failure(for: error)
        } catch {
            throw .unexpected(status: nil, message: error.localizedDescription)
        }
    }

    /// A crash-report entry (#326) for answers that should never happen: a
    /// server error, or a response the app could not read (the API and the
    /// app disagree). Only the kind and the status go out. 502/503 are
    /// TMDB being down, which the backend already handles, so not reported.
    static func reportIfUnexpected(_ error: ErrorResponse) {
        switch error {
        case .error(let status, _, _, let underlying):
            if underlying is DecodingError {
                CrashReporting.recordNonFatal("api.decoding", code: 0)
            } else if status >= 500, status != 502, status != 503 {
                CrashReporting.recordNonFatal("api.server", code: status)
            }
        }
    }

    /// Maps an HTTP status onto something the UI knows how to show.
    static func failure(for error: ErrorResponse) -> APIFailure {
        switch error {
        case .error(let status, let body, _, let underlying):
            // A transport failure surfaces here wrapped rather than as a bare
            // URLError, so unwrap before deciding this was the server's fault.
            if let urlError = underlying as? URLError {
                return failure(for: urlError)
            }
            // A refusal that says why (the social routes do, as a `code`) is
            // carried with its reason. Checked before the status, so a 403
            // that means "their lists are private" is not taken for an expired
            // session and answered with a renewal.
            if let code = problemCode(body) {
                return .unexpected(status: status, message: code)
            }
            switch status {
            case 401, 403: return .unauthorised
            case 404: return .notFound
            // The backend reports an unreachable or unconfigured TMDB as
            // 502/503 while still serving the user's own data, so this must
            // not read as a total outage.
            case 502, 503: return .upstream
            default: return .unexpected(status: status, message: nil)
            }
        }
    }

    static func failure(for error: URLError) -> APIFailure {
        switch error.code {
        case .notConnectedToInternet, .networkConnectionLost,
             .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed, .timedOut,
             .dataNotAllowed, .internationalRoamingOff:
            // All one thing to a user standing in a lift.
            return .offline
        case .secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate,
             .serverCertificateNotYetValid, .serverCertificateHasUnknownRoot:
            // What a hotel's or a train's sign-in page looks like from here:
            // something other than the server answered. No connection to
            // speak of, so the same as none, as it is on Android (#412).
            return .offline
        default:
            // No answer from the server either, for a reason of the
            // connection's own (a reply that was no HTTP, a redirect loop, a
            // request that was cut off). It keeps URLSession's code, which is
            // below zero: not shown as offline, since a kept list would be
            // the wrong thing to fall back to, but told apart from a server
            // failure by the offline queue, which must not count it against
            // the change (#412).
            return .unexpected(status: error.code.rawValue, message: error.localizedDescription)
        }
    }

    /// The `code` of an RFC 9457 problem body, or nil when there is none.
    static func problemCode(_ body: Data?) -> String? {
        guard let body,
              let object = try? JSONSerialization.jsonObject(with: body) as? [String: Any],
              let code = object["code"] as? String,
              !code.isEmpty
        else { return nil }
        return code
    }
}

private extension SearchResponse {
    /// Without hits of a kind this build does not know (#438): it could
    /// neither open nor add them.
    var openable: SearchResponse {
        var known = self
        known.results.removeAll { $0.titleType == .unknownDefaultOpenApi }
        return known
    }
}
