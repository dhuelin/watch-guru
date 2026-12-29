import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// From the taste setup into the app (#416): the series somebody is still
/// watching are picked on the summary, so that Up Next has something to show.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct FirstStepsTests {

    private let server = StubServer()

    private var client: WatchGuruClient {
        WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests())
    }

    private static func card(_ id: Int64, _ type: TasteCard.TitleType = .tvSeries) -> TasteCard {
        TasteCard(genreIds: [], genres: [], providerId: id, reason: .popular, title: "Title \(id)", titleType: type)
    }

    /// The deck, with its first two series and the film between them sorted
    /// as watched.
    private func swiped() async -> TasteSetupModel {
        let cards = [Self.card(1), Self.card(2, .movie), Self.card(3)] + (4...9).map { Self.card($0) }
        server.answers { request in
            if request.path.hasSuffix("/deck") { return .json(TasteDeckResponse(cards: cards)) }
            if request.path.hasSuffix("/swipes") { return .json(TasteSwipeResponse()) }
            return .done
        }
        let model = TasteSetupModel(client: client)
        await model.loadMoreIfNeeded()
        for card in cards.prefix(3) { model.swipe(.seen, cardKey: TasteSetupModel.key(card)) }
        await model.drain()
        return model
    }

    /// What the swipes said about a series still being watched, in order.
    private func answers(for id: Int64) -> [Bool?] {
        server.requests.compactMap { request -> TasteSwipe? in
            guard request.method == "POST" else { return nil }
            return try? JSONDecoder().decode(TasteSwipe.self, from: request.body)
        }
        .filter { $0.providerId == id }
        .map(\.stillWatching)
    }

    @Test("the summary asks about the series marked as watched, not the films")
    func series() async {
        let model = await swiped()
        #expect(model.history.filter(\.isWatchedSeries).map(\.card.providerId) == [1, 3])
    }

    @Test("a series can be kept in Up Next after later swipes, and let go again")
    func stillWatching() async throws {
        let model = await swiped()
        let first = try #require(model.history.first)

        model.setStillWatching(first.id, true)
        model.setStillWatching(first.id, true)
        await model.drain()
        #expect(model.history.first?.stillWatching == true)
        #expect(answers(for: 1) == [nil, true])
        // The offer under the last card is about the last card.
        #expect(model.canMarkStillWatching)

        model.setStillWatching(first.id, false)
        await model.drain()
        #expect(model.history.first?.stillWatching == false)
        #expect(answers(for: 1) == [nil, true, false])
    }

    @Test("the offer under the card and the summary say the same")
    func offer() async {
        let model = await swiped()
        model.markStillWatching()
        #expect(model.history.last?.stillWatching == true)
        #expect(!model.canMarkStillWatching)
    }

    @Test("what changes the library on the summary is told once it has arrived")
    func told() async throws {
        let model = await swiped()
        var told: [Int] = []
        model.onLibraryChanged = { told.append(answers(for: 1).count) }
        let first = try #require(model.history.first)
        model.setStillWatching(first.id, true)
        #expect(told.isEmpty)
        await model.drain()
        #expect(told == [2])
    }

    // MARK: Up Next with nothing in it

    private func home() -> HomeModel {
        let folder = FileManager.default.temporaryDirectory.appending(path: "first-steps-\(UUID().uuidString)")
        let client = client
        return HomeModel(client: client, offline: OfflineClient(
            client: client,
            cache: SnapshotCache(store: InMemoryOfflineStore()),
            queue: MutationQueue(store: InMemoryOfflineStore()),
            feed: WidgetFeedStore(directory: folder),
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art"))))
    }

    @Test("the empty screen stays while it is read again, and when that fails")
    func emptyStays() async {
        let home = home()
        await home.load()
        #expect(home.nothingOnTheGo)

        let gate = Gate()
        server.answers { request in
            await gate.pass()
            return StubServer.usual(request)
        }
        let again = Task { await home.load() }
        await gate.reached()
        #expect(home.nothingOnTheGo)
        #expect(home.isReading)
        gate.open()
        await again.value
        #expect(home.nothingOnTheGo)
        #expect(!home.isReading)

        server.answers { _ in .status(503) }
        await home.load()
        #expect(home.nothingOnTheGo)
        #expect(!home.isReading)
    }

    @Test("after the taste setup it is not said to be empty before it is known")
    func notEmptyYet() async {
        let home = home()
        await home.load()
        let gate = Gate()
        server.answers { request in
            await gate.pass()
            return StubServer.usual(request)
        }
        let again = Task { await home.load(quiet: false) }
        await gate.reached()
        #expect(!home.nothingOnTheGo)
        gate.open()
        await again.value
        #expect(home.nothingOnTheGo)
    }

    @Test("left while it is read after the taste setup, it is still to be read")
    func cutShort() async {
        let home = home()
        await home.load()
        let gate = Gate()
        server.answers { request in
            await gate.pass()
            return StubServer.usual(request)
        }
        let again = Task { await home.load(quiet: false) }
        await gate.reached()
        again.cancel()
        gate.open()
        await again.value
        // Not "nothing on the go", and not a spinner nobody will stop.
        #expect(!home.nothingOnTheGo)
        #expect(!home.isReading)

        server.answers { StubServer.usual($0) }
        await home.load()
        #expect(home.nothingOnTheGo)
    }

    @Test("filters that leave nothing can all be taken off at once")
    func historyShowsAll() async {
        server.answers { _ in StubServer.Answer(status: 200, body: Data("[]".utf8)) }
        let model = HistoryModel(client: client)
        #expect(!model.isNarrowed)
        model.query = "nothing like it"
        model.type = .films
        model.serviceId = 8
        model.range = DateRange(from: Date(), to: nil)
        // Not while a search is typed, only once it has been asked.
        #expect(!model.isNarrowed)
        await model.load()
        #expect(model.isNarrowed)
        await model.showAll()
        #expect(!model.isNarrowed)
        // The filters themselves stay.
        #expect(model.hasBeenNarrowed)
    }
}
