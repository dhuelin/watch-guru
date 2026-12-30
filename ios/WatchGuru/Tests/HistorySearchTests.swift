import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The search box over History (#482).
@Suite(.timeLimit(.minutes(1)))
@MainActor
struct HistorySearchTests {

    private let server = StubServer()
    private let model: HistoryModel

    init() {
        model = HistoryModel(client: WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(
                accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests()))
        server.answers { _ in .json([WatchEventResponse]()) }
    }

    @Test("the same words are asked for once, however often the search is sent")
    func once() async {
        await model.load()
        await model.search()
        #expect(!model.hasBeenNarrowed)

        model.query = "Dark"
        await model.search()
        #expect(model.isNarrowed)
        #expect(server.requests.last?.query?.contains("query=Dark") == true)
        let asked = server.requests.count
        await model.search()
        model.query = "Dark "
        await model.search()
        #expect(server.requests.count == asked)

        // Emptied, by the clear button or Cancel: everything again.
        model.query = ""
        await model.search()
        #expect(server.requests.count == asked + 1)
        #expect(!model.isNarrowed)
    }

    @Test("words whose search failed can be sent again")
    func again() async {
        server.answers { _ in .status(500) }
        model.query = "Dark"
        await model.search()
        server.answers { _ in .json([WatchEventResponse]()) }
        await model.search()
        guard case .empty = model.state else {
            Issue.record("still \(model.state)")
            return
        }
    }

    @Test("Show all empties the box and does not search again")
    func showAll() async {
        model.query = "Dark"
        model.type = .films
        await model.search()
        await model.showAll()
        let asked = server.requests.count
        await model.search()
        #expect(server.requests.count == asked)
        #expect(model.query.isEmpty)
        #expect(!model.isNarrowed)
    }
}
