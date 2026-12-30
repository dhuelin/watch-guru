import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// A batch of an import that meets a busy server is asked for again (#520).
@MainActor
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

    @Test func stopsWhenTheUserHasLeft() async throws {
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
}
