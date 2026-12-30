import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// A connection that is slow rather than gone (#439): Up Next and the
/// Library show what they last knew, and the answer when it comes.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct SlowConnectionTests {

    private let server = StubServer()
    private let client: WatchGuruClient
    private let offline: OfflineClient

    init() {
        let folder = FileManager.default.temporaryDirectory.appending(path: "slow-tests-\(UUID().uuidString)")
        client = WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(
                accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests())
        offline = OfflineClient(
            client: client,
            cache: SnapshotCache(store: InMemoryOfflineStore()),
            queue: MutationQueue(store: InMemoryOfflineStore()),
            feed: WidgetFeedStore(directory: folder),
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art")))
    }

    private nonisolated static func card(_ episode: Int64) -> UpNextResponse {
        UpNextResponse(
            airedEpisodes: 10, nextEpisodeCode: "S01E0\(episode)", nextEpisodeId: episode,
            primaryTitle: "Severance", titleId: 9, watchedEpisodes: Int(episode) - 1)
    }

    private nonisolated static func item(_ id: Int64) -> WatchlistItemResponse {
        WatchlistItemResponse(
            addedAt: Date(timeIntervalSince1970: 1_800_000_000), favorite: false, id: id, priority: 0,
            status: .watching, title: SeriesOnServer.title(nil))
    }

    /// Answers with `first` until the gate matters: the second read waits
    /// there and then gets `then`.
    private func answers(_ line: String, first: StubServer.Answer, gate: Gate, then: StubServer.Answer) {
        let once = Once()
        server.answers { request in
            guard request.line == line else { return StubServer.usual(request) }
            if once.first() { return first }
            await gate.pass()
            return then
        }
    }

    /// Waits for something the model does on its own; the suite's time limit
    /// ends a test where it never comes.
    private func until(_ condition: () -> Bool) async {
        while !condition() {
            do { try await Task.sleep(for: .milliseconds(2)) } catch { return }
        }
    }

    @Test func upNextShowsTheLastListAndThenTheAnswer() async throws {
        let gate = Gate()
        answers(StubServer.Path.upNext, first: .json([Self.card(2)]), gate: gate, then: .json([Self.card(3)]))
        _ = try await offline.upNext()

        let home = HomeModel(client: client, offline: offline, patience: .milliseconds(1))
        let load = Task { await home.load() }
        await until { home.state.value != nil }
        #expect(home.isReading)
        #expect(home.state.value?.map(\.nextEpisodeId) == [2])

        gate.open()
        await load.value
        #expect(!home.isReading)
        #expect(home.state.value?.map(\.nextEpisodeId) == [3])
    }

    @Test func upNextKeepsTheLastListWhenTheAnswerIsAFailure() async throws {
        let gate = Gate()
        answers(StubServer.Path.upNext, first: .json([Self.card(2)]), gate: gate, then: .status(404))
        _ = try await offline.upNext()

        let home = HomeModel(client: client, offline: offline, patience: .milliseconds(1))
        let load = Task { await home.load() }
        await until { home.state.value != nil }
        gate.open()
        await load.value

        guard case .content(let shown) = home.state else {
            Issue.record("expected the list, not \(home.state)"); return
        }
        #expect(shown.map(\.nextEpisodeId) == [2])
    }

    @Test func aQuickAnswerShowsNothingElse() async throws {
        let gate = Gate()
        answers(StubServer.Path.upNext, first: .json([Self.card(2)]), gate: gate, then: .json([Self.card(3)]))
        _ = try await offline.upNext()

        let home = HomeModel(client: client, offline: offline, patience: .seconds(3600))
        let load = Task { await home.load() }
        await gate.reached()
        #expect(home.state.value == nil)
        gate.open()
        await load.value
        #expect(home.state.value?.map(\.nextEpisodeId) == [3])
    }

    @Test func theLibraryDoesTheSame() async throws {
        let gate = Gate()
        answers("GET /api/v1/me/watchlist", first: .json([Self.item(1)]), gate: gate,
                then: .json([Self.item(1), Self.item(2)]))
        _ = try await offline.library()

        let library = LibraryModel(client: client, offline: offline, patience: .milliseconds(1))
        let load = Task { await library.load() }
        await until { library.state.value != nil }
        #expect(library.state.value?.map(\.id) == [1])

        gate.open()
        await load.value
        #expect(library.state.value?.map(\.id) == [1, 2])
    }

    @Test func withoutACopyThereIsNothingToShow() async throws {
        let gate = Gate()
        server.answers { request in
            await gate.pass()
            return StubServer.usual(request)
        }
        let home = HomeModel(client: client, offline: offline, patience: .milliseconds(1))
        let load = Task { await home.load() }
        await gate.reached()
        try await Task.sleep(for: .milliseconds(30))
        #expect(home.state.value == nil)
        gate.open()
        await load.value
    }

    /// The first load belongs to the screen, and ends when a title is opened
    /// from it.
    @Test func leavingTheScreenKeepsTheLastListAndAsksAgainOnReturn() async throws {
        let gate = Gate()
        server.answers { request in
            switch request.line {
            case StubServer.Path.upNext: .json([Self.card(2)])
            case "GET /api/v1/me/watchlist": .json([Self.item(1)])
            default: StubServer.usual(request)
            }
        }
        _ = try await offline.upNext()
        _ = try await offline.library()
        server.answers { request in
            switch request.line {
            case StubServer.Path.upNext, "GET /api/v1/me/watchlist": await gate.pass()
            default: break
            }
            return StubServer.usual(request)
        }

        let home = HomeModel(client: client, offline: offline, patience: .milliseconds(1))
        let library = LibraryModel(client: client, offline: offline, patience: .milliseconds(1))
        let loads = [Task { await home.load() }, Task { await library.load() }]
        await until { home.state.value != nil && library.state.value != nil }
        // Both requests are on their way: one cancelled just before it is sent
        // goes out all the same, and the load ends with its time limit.
        await gate.reached(2)
        loads.forEach { $0.cancel() }
        for load in loads { await load.value }

        #expect(home.state.value?.map(\.nextEpisodeId) == [2])
        #expect(home.wantsAnswer)
        #expect(library.state.value?.map(\.id) == [1])
        #expect(library.wantsAnswer)
        gate.open()
    }

    @Test func aChangeToTheLastListDoesNotLeaveItStanding() async throws {
        let gate = Gate()
        // Title 3 was added on another device since.
        answers("GET /api/v1/me/watchlist", first: .json([Self.item(1), Self.item(2)]), gate: gate,
                then: .json([Self.item(2), Self.item(3)]))
        _ = try await offline.library()

        let library = LibraryModel(client: client, offline: offline, patience: .milliseconds(1))
        let load = Task { await library.load() }
        await until { library.state.value != nil }
        await library.remove(Self.item(1))
        #expect(library.state.value?.map(\.id) == [2])

        gate.open()
        await load.value
        await until { !library.wantsAnswer }
        #expect(library.state.value?.map(\.id) == [2, 3])
    }

    @Test func afterATimeoutTheLastListIsStillNotTheAnswer() async throws {
        let gate = Gate()
        gate.open()
        answers("GET /api/v1/me/watchlist", first: .json([Self.item(1)]), gate: gate, then: .init(failure: .timedOut))
        _ = try await offline.library()
        answers(StubServer.Path.upNext, first: .json([Self.card(2)]), gate: gate, then: .init(failure: .timedOut))
        _ = try await offline.upNext()
        server.answers { _ in .init(failure: .timedOut) }

        let home = HomeModel(client: client, offline: offline)
        let library = LibraryModel(client: client, offline: offline)
        await home.load()
        await library.load()
        #expect(home.state.value?.map(\.nextEpisodeId) == [2])
        #expect(home.wantsAnswer)
        #expect(library.state.value?.map(\.id) == [1])
        #expect(library.wantsAnswer)

        // Emptied on the phone, it is an empty library, not one to be read.
        await library.remove(Self.item(1))
        await library.load()
        #expect(library.nothingLeft)
    }

    @Test func aListAskedForBeforeATitleWasTakenOutDoesNotBringItBack() async throws {
        let gate = Gate()
        server.answers { request in
            guard request.method == "GET" else { return .done }
            await gate.pass()
            return .json([Self.item(1), Self.item(2)])
        }
        let read = Task { try await offline.library() }
        await gate.reached()
        _ = await offline.removeFromLibrary(itemId: 1, mediaType: .tv, wasOnWatchlist: false)
        gate.open()

        #expect(try await read.value.map(\.id) == [2])
        #expect(await offline.keptLibrary()?.map(\.id) == [2])
    }

    @Test func aTitleTakenOutIsGoneFromTheLastListToo() async throws {
        answers("GET /api/v1/me/watchlist", first: .json([Self.item(1), Self.item(2)]), gate: Gate(), then: .done)
        _ = try await offline.library()

        _ = await offline.removeFromLibrary(itemId: 1, mediaType: .tv, wasOnWatchlist: false)

        #expect(await offline.keptLibrary()?.map(\.id) == [2])
    }

    @Test func aTraktSyncThatOutlastsTheRequestIsFollowed() async throws {
        let sync = "POST /api/v1/me/streaming-accounts/trakt/sync"
        let status = "GET /api/v1/me/streaming-accounts/trakt"
        func answer(running: Bool) -> StubServer.Answer {
            .json(TraktStatusResponse(
                connected: true, recentRuns: [],
                watchlistSync: WatchlistSyncResponse(
                    addedHere: 0, addedThere: 0, enabled: false, removedHere: 0, removedThere: 0, running: running)))
        }
        let (busy, idle) = (answer(running: true), answer(running: false))
        server.answers { request in
            switch request.line {
            case sync: .init(failure: .timedOut)
            case status: busy
            default: .done
            }
        }
        let trakt = TraktModel(client: client)
        await trakt.syncNow()
        #expect(trakt.failureMessage == nil)
        #expect(trakt.state.value?.watchlistSync.running == true)
        trakt.stopFollowing()

        // One that is not running did fail.
        server.answers { $0.line == sync ? .init(failure: .timedOut) : idle }
        await trakt.syncNow()
        #expect(trakt.failureMessage != nil)
    }

    /// The system's own limit is a minute.
    @Test func aRequestIsGivenUpAfterHalfAMinuteOfSilence() throws {
        func timeout(_ builder: URLSessionRequestBuilder<Bool>.Type) throws -> TimeInterval {
            try builder.init(
                method: "GET", URLString: "https://stub.invalid/", parameters: nil, requiresAuthentication: false
            ).createURLRequest(
                urlSession: URLSession.shared, method: .get, encoding: AsItIs(), headers: [:]
            ).timeoutInterval
        }
        let requests = PatientRequests()
        let decodable: RequestBuilder<Bool>.Type = requests.getBuilder()
        let plain: RequestBuilder<Bool>.Type = requests.getNonDecodableBuilder()

        #expect(try timeout(#require(decodable as? URLSessionRequestBuilder<Bool>.Type)) == 30)
        #expect(try timeout(#require(plain as? URLSessionRequestBuilder<Bool>.Type)) == 30)
    }
}

private extension LibraryModel {
    var nothingLeft: Bool {
        if case .empty = state { return true }
        return false
    }
}

/// Leaves the request as it is.
private struct AsItIs: ParameterEncoding {
    func encode(request: URLRequest, with parameters: [String: any Sendable]?) throws -> URLRequest { request }
}
