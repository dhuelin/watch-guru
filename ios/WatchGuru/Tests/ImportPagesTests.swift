import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The rows of a long preview come a page at a time (#520).
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct ImportPagesTests {

    private let server = StubServer()

    private var client: WatchGuruClient {
        WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests())
    }

    private nonisolated static func rows(_ numbers: Range<Int>, ref: String? = nil) -> [ImportRowResponse] {
        numbers.map {
            ImportRowResponse(
                candidates: [], sourceRef: ref ?? "row:\($0)", status: .matched, titleId: Int64($0), titleText: "Film \($0)")
        }
    }

    private nonisolated static func preview(
        _ rows: [ImportRowResponse], of total: Int, continuation: String? = "the-file"
    ) -> ImportPreviewResponse {
        ImportPreviewResponse(
            alreadyImported: 0, continuation: continuation, pendingRows: 0, problems: [],
            rows: rows, source: .netflix, totalRows: total, warnings: ["a note"])
    }

    @Test func fetchesTheRestInOrder() async throws {
        server.answers { request in
            let from = request.query == "from=2" ? 2 : 4
            return .json(ImportRowsResponse(rows: Self.rows(from..<min(from + 2, 5))))
        }
        let whole = try await client.withAllRows(Self.preview(Self.rows(0..<2), of: 5))
        #expect(whole.rows == Self.rows(0..<5))
        #expect(whole.warnings == ["a note"])
        #expect(server.requests.map(\.query) == ["from=2", "from=4"])
        #expect(server.requests.allSatisfy { $0.line == "GET /api/v1/me/imports/preview/the-file/rows" })
    }

    @Test func aLostPageIsAskedForAgainTwiceAtMost() async throws {
        let once = Once()
        server.answers { _ in once.first() ? .unreachable : .json(ImportRowsResponse(rows: Self.rows(2..<5))) }
        let whole = try await client.withAllRows(Self.preview(Self.rows(0..<2), of: 5))
        #expect(whole.rows == Self.rows(0..<5))
        #expect(server.requests.count == 2)

        server.answers { _ in .unreachable }
        await #expect(throws: APIFailure.offline) {
            _ = try await client.withAllRows(Self.preview(Self.rows(0..<2), of: 5))
        }
        #expect(server.requests.count == 5)
    }

    @Test func aWholePreviewAsksForNothingMore() async throws {
        let whole = Self.preview(Self.rows(0..<5), of: 5, continuation: nil)
        #expect(try await client.withAllRows(whole) == whole)
        #expect(server.requests.isEmpty)
    }

    @Test func aPageThatFailsOrIsEmptyFailsThePreview() async throws {
        let client = self.client
        server.answers { _ in .status(404) }
        await #expect(throws: APIFailure.notFound) {
            _ = try await client.withAllRows(Self.preview(Self.rows(0..<2), of: 5))
        }
        server.answers { _ in .json(ImportRowsResponse(rows: [])) }
        await #expect(throws: APIFailure.self) {
            _ = try await client.withAllRows(Self.preview(Self.rows(0..<2), of: 5))
        }
    }

    /// Two rows with one reference ended the app (#593).
    @Test func oneReferenceTwiceDoesNotEndTheApp() async throws {
        server.answers { _ in .json(Self.preview(Self.rows(0..<2, ref: "same"), of: 2, continuation: nil)) }
        let file = FileManager.default.temporaryDirectory.appending(path: "import-\(UUID().uuidString).csv")
        try Data("Title,Date\nHeat,1/2/20\n".utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }

        let model = ImportModel(client: client)
        await model.fileChosen(file)
        #expect(model.chosen == ["same": 0])
    }

    /// Up Next and the Library read again once an import has ended, also one
    /// that failed: rows may have landed all the same (#455).
    @Test func tellsTheOtherScreensWhenItHasEnded() async throws {
        let model = ImportModel(client: client)
        var told = 0
        model.onCommitted = { told += 1 }

        server.answers { _ in .status(500) }
        model.stage = .previewing(Self.preview(Self.rows(0..<2), of: 2, continuation: nil))
        await model.commit()
        #expect(told == 0, "nothing was selected, so nothing was sent")

        model.choose(Self.rows(0..<1)[0], titleId: 1)
        await model.commit()
        #expect(told == 1)

        server.answers { _ in .json(ImportResultResponse(failed: 0, imported: 1, problems: [], skipped: 0)) }
        await model.commit()
        #expect(told == 2)
        #expect(model.commitProgress == nil)
    }
}
