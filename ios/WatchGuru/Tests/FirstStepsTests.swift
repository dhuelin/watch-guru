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

    @Test("filters that leave nothing can all be taken off at once")
    func historyShowsAll() async {
        server.answers { _ in StubServer.Answer(status: 200, body: Data("[]".utf8)) }
        let model = HistoryModel(client: client)
        #expect(!model.isNarrowed)
        model.query = "nothing like it"
        model.type = .films
        model.serviceId = 8
        model.range = DateRange(from: Date(), to: nil)
        #expect(model.isNarrowed)
        await model.showAll()
        #expect(!model.isNarrowed)
    }
}
