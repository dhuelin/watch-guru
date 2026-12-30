import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Deleting a viewing from History, and taking that back (#457).
@Suite(.timeLimit(.minutes(1)))
@MainActor
struct HistoryDeleteTests {

    private let server = StubServer()
    private let undo = UndoCenter()
    private let model: HistoryModel

    private nonisolated static func delete(_ id: Int64) -> String { "DELETE /api/v1/me/watch-events/\(id)" }

    init() {
        model = HistoryModel(client: WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(
                accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests()))
        model.undo = undo
    }

    /// History with viewings 1, 2 and 3; `deleting` is the answer to a delete.
    private func load(deleting answer: StubServer.Answer = .done) async throws -> [WatchEventResponse] {
        let events = (1...3).map { id in
            WatchEventResponse(
                id: Int64(id), primaryTitle: "Series \(id)", rewatch: false, titleId: 9,
                watchedAt: Date(timeIntervalSince1970: 1_800_000_000 - Double(id)))
        }
        server.answers { $0.method == "DELETE" ? answer : .json(events) }
        await model.load()
        return try #require(model.state.value)
    }

    private var shown: [Int64] { (model.state.value ?? []).map(\.id) }

    private func until(_ done: () -> Bool) async throws {
        while !done() { try await Task.sleep(for: .milliseconds(5)) }
    }

    @Test("a deleted row goes at once, and Undo brings it back with nothing sent")
    func undone() async throws {
        let events = try await load()
        model.delete(events[1])
        #expect(shown == [1, 3])

        undo.undoFromBanner(try #require(undo.current).id)
        try await until { shown == [1, 2, 3] }
        undo.settle()
        #expect(undo.current == nil)
        #expect(server.changes.isEmpty)
    }

    @Test("what a banner holds back is done once, and never after Undo")
    func heldBack() async throws {
        var done = 0
        var undone = 0
        undo.hold("Deleted", then: { done += 1 }, undo: { undone += 1 })
        undo.undoFromBanner(try #require(undo.current).id)
        undo.settle()
        try await until { undone == 1 }
        #expect(done == 0)

        undo.hold("Deleted", then: { done += 1 }, undo: { undone += 1 })
        let id = try #require(undo.current).id
        undo.settle()
        undo.settle()
        undo.perform(id)
        #expect(done == 1)
        #expect(undone == 1)
    }

    @Test("a refusal waits for the banner that still offers an undo")
    func refusalWaits() async throws {
        var done = 0
        undo.hold("Deleted", then: { done += 1 }, undo: {})
        undo.refused(nil) {}
        #expect(done == 0)
        #expect(undo.current?.held == true)

        undo.settle()
        #expect(done == 1)
        #expect(undo.current?.isError == true)
    }

    @Test("the only row can be brought back too")
    func onlyRow() async throws {
        let event = WatchEventResponse(
            id: 1, primaryTitle: "Series", rewatch: false, titleId: 9,
            watchedAt: Date(timeIntervalSince1970: 1_800_000_000))
        server.answers { _ in .json([event]) }
        await model.load()
        model.delete(event)
        #expect(shown.isEmpty)
        undo.undoFromBanner(try #require(undo.current).id)
        try await until { shown == [1] }
        #expect(server.changes.isEmpty)
    }

    @Test("the server is told once the banner has gone, and the screens behind with it")
    func done() async throws {
        let events = try await load()
        var told = 0
        model.onDeleted = { told += 1 }
        model.delete(events[1])
        #expect(server.changes.isEmpty)

        undo.settle()
        undo.settle()
        try await until { told == 1 }
        #expect(server.changes == [Self.delete(2)])
        #expect(shown == [1, 3])
    }

    @Test("another banner in its place does not lose the delete")
    func replaced() async throws {
        let events = try await load()
        model.delete(events[0])
        model.delete(events[1])
        try await until { server.changes == [Self.delete(1)] }
        // A note waits: it would end the chance to undo.
        undo.notify("Something else")
        #expect(undo.current?.held == true)
        #expect(server.changes == [Self.delete(1)])
        undo.offer("Marked S1 E1 watched") { true }
        try await until { server.changes == [Self.delete(1), Self.delete(2)] }
        #expect(shown == [3])
    }

    @Test("a refused delete brings the row back and says so, and Retry deletes it")
    func refused() async throws {
        let events = try await load(deleting: .status(500))
        model.delete(events[1])
        undo.settle()
        try await until { undo.current?.isError == true }
        #expect(shown == [1, 2, 3])

        server.answers { _ in .done }
        undo.retryFromBanner(try #require(undo.current))
        try await until { server.changes.count == 2 }
        #expect(shown == [1, 3])
    }

    @Test("a viewing that is gone already is deleted")
    func gone() async throws {
        let events = try await load(deleting: .status(404))
        var told = false
        model.onDeleted = { told = true }
        model.delete(events[1])
        undo.settle()
        try await until { told }
        #expect(undo.current == nil)
        #expect(shown == [1, 3])
    }

    @Test("correcting an entry sends only what changed")
    func correctsTheReviewAlone() async throws {
        let events = try await load()
        server.answers { $0.method == "GET" ? .json(events) : .json(events[1]) }
        await model.edit(events[1], review: ReviewWatch(note: "Better", rating: 7))

        #expect(server.changes == ["PUT /api/v1/me/watch-events/2/review"])
        #expect(undo.current == nil)
    }

    @Test("a refused correction says so and is sent again on Retry")
    func refusedCorrection() async throws {
        let events = try await load()
        server.answers { $0.method == "GET" ? .json(events) : .unreachable }
        await model.edit(events[1], review: ReviewWatch(note: "Better", rating: 7))
        #expect(shown == [1, 2, 3])
        let before = server.changes.count

        server.answers { $0.method == "GET" ? .json(events) : .json(events[1]) }
        undo.retryFromBanner(try #require(undo.current))
        try await until { server.changes.count > before }
    }

    @Test("Retry leaves out what was corrected again since")
    func retryAfterANewerCorrection() async throws {
        let events = try await load()
        server.answers { $0.method == "GET" ? .json(events) : .unreachable }
        await model.edit(events[1], serviceId: 7, review: ReviewWatch(note: "First", rating: 7))
        let offer = try #require(undo.current)

        server.answers { $0.method == "GET" ? .json(events) : .json(events[1]) }
        await model.edit(events[1], review: ReviewWatch(note: "Second", rating: 8))
        let before = server.changes.count
        await offer.retry?()
        #expect(server.changes.dropFirst(before) == ["PATCH /api/v1/me/watch-events/2"])
    }
}
