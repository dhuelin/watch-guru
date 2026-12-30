import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// A batch of an import that meets a busy server is asked for again (#520).
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct RetryAfterTests {

    /// How long each wait was.
    private final class Waits: @unchecked Sendable {
        private let lock = NSLock()
        private var all: [Int] = []
        var seconds: [Int] { lock.withLock { all } }
        func add(_ seconds: Int) { lock.withLock { all.append(seconds) } }
    }

    private func refused(_ status: Int = 429, retryAfter: String? = "15") throws -> ErrorResponse {
        let url = try #require(URL(string: "https://example.invalid"))
        let response = HTTPURLResponse(
            url: url, statusCode: status, httpVersion: nil,
            headerFields: retryAfter.map { ["Retry-After": $0] })
        return .error(status, nil, response, CocoaError(.coderReadCorrupt))
    }

    @Test func waitsAsLongAsTheServerAsks() async throws {
        let waits = Waits()
        var answers: [ErrorResponse] = [try refused(), try refused(retryAfter: "40")]
        let answer = try await RetryAfter.whenNotBusy(pause: { waits.add($0) }) {
            guard answers.isEmpty else { throw answers.removeFirst() }
            return "matched"
        }
        #expect(answer == "matched")
        #expect(waits.seconds == [15, 40])
    }

    @Test func givesUpInTheEnd() async throws {
        let waits = Waits()
        let busy = try refused()
        var asked = 0
        await #expect(throws: ErrorResponse.self) {
            try await RetryAfter.whenNotBusy(tries: 3, pause: { waits.add($0) }) { () async throws -> String in
                asked += 1
                throw busy
            }
        }
        #expect(asked == 3)
        #expect(waits.seconds == [15, 15])
    }

    @Test func throwsWhatWaitingCannotHelp() async throws {
        let waits = Waits()
        let answers = [
            try refused(retryAfter: nil),
            try refused(retryAfter: "Wed, 30 Dec 2026 10:00:00 GMT"),
            try refused(retryAfter: "61"),
            try refused(404),
            try refused(503),
        ]
        for given in answers {
            var asked = 0
            await #expect(throws: ErrorResponse.self) {
                try await RetryAfter.whenNotBusy(pause: { waits.add($0) }) { () async throws -> String in
                    asked += 1
                    throw given
                }
            }
            #expect(asked == 1)
        }
        #expect(waits.seconds.isEmpty)
    }

    @Test func stopsWhenTheWaitIsCancelled() async throws {
        let busy = try refused()
        var asked = 0
        await #expect(throws: CancellationError.self) {
            try await RetryAfter.whenNotBusy(pause: { _ in throw CancellationError() }) { () async throws -> String in
                asked += 1
                throw busy
            }
        }
        #expect(asked == 1)
    }

    // MARK: An import

    private func client(_ server: StubServer) -> WatchGuruClient {
        WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests())
    }

    private nonisolated static func preview(pending: Int) -> StubServer.Answer {
        .json(ImportPreviewResponse(
            alreadyImported: 0, continuation: pending > 0 ? "the-file" : nil, pendingRows: pending,
            problems: [], rows: [], source: .imdb, totalRows: 100, warnings: []))
    }

    @Test func aBatchIsAskedForAgain() async throws {
        let server = StubServer()
        let first = Once()
        server.answers { _ in first.first() ? .busy(for: 1) : Self.preview(pending: 0) }
        let preview = try await client(server).continueImportPreview(continuation: "the-file")
        #expect(preview.pendingRows == 0)
        #expect(server.changes == Array(repeating: "POST /api/v1/me/imports/preview/the-file", count: 2))
    }

    /// Without this an import would go on asking, for nobody, and take the
    /// turns other people's imports wait for.
    @Test func leavingTheScreenEndsTheImport() async throws {
        let server = StubServer()
        let batch = Gate()
        batch.open()
        server.answers { request in
            guard request.line.hasSuffix("/the-file") else { return Self.preview(pending: 60) }
            await batch.pass()
            return .busy(for: 60)
        }
        let file = FileManager.default.temporaryDirectory.appending(path: "import-\(UUID().uuidString).csv")
        try Data("title,year,type\nHeat,1995,movie\n".utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }

        let model = ImportModel(client: client(server))
        let ended = Gate()
        ended.open()
        var screen: ScreenWork? = ScreenWork()
        screen?.run {
            await model.fileChosen(file)
            await ended.pass()
        }
        await batch.reached()
        // The answer is on its way or the wait has begun: either way it ends.
        screen = nil
        let left = ContinuousClock.now
        await ended.reached()

        #expect(ContinuousClock.now - left < .seconds(30))
        #expect(model.failureMessage == nil)
        #expect(server.changes.count == 2)
    }
}
