import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// History goes on past its first page, a page at a time (#408).
///
/// Two rows a page throughout, so a reload's wide page is eight.
@MainActor
struct HistoryPagesTests {

    /// What was asked for, in order: page and size.
    @MainActor
    private final class Asked {
        var pages: [[Int]] = []
    }

    /// Holds an answer back until the test lets it go.
    @MainActor
    private final class Gate {
        private var open = false
        private var waiting: [CheckedContinuation<Void, Never>] = []

        func pass() async {
            if open { return }
            await withCheckedContinuation { waiting.append($0) }
        }

        func lift() {
            open = true
            waiting.forEach { $0.resume() }
            waiting = []
        }
    }

    /// A history of these viewings, newest first, handed out by position.
    private func history(_ ids: [Int64], asked: Asked = Asked()) -> HistoryPages.Fetch {
        { page, size in
            asked.pages.append([page, size])
            return .success(ids.dropFirst(page * size).prefix(size).map { Self.event($0) })
        }
    }

    private func ids(_ pages: HistoryPages) -> [Int64] {
        pages.rows.map(\.id)
    }

    @Test func theNextPageIsAddedUnderTheFirst() async {
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)

        #expect(await pages.first(history([1, 2, 3, 4, 5], asked: asked)) == .done)
        #expect(ids(pages) == [1, 2])
        #expect(pages.end == .more)

        #expect(await pages.more())
        #expect(ids(pages) == [1, 2, 3, 4])
        #expect(pages.end == .more)

        #expect(await pages.more())
        #expect(ids(pages) == [1, 2, 3, 4, 5])
        #expect(pages.end == .complete)
        #expect(asked.pages == [[0, 2], [1, 2], [2, 2]])
    }

    @Test func nothingIsAskedOnceEverythingIsHere() async {
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1], asked: asked))
        #expect(pages.end == .complete)

        #expect(await pages.more() == false)
        #expect(await pages.more(retry: true) == false)

        #expect(asked.pages == [[0, 2]])
    }

    @Test func anEmptyPageEndsAHistoryOfExactlyTwoPages() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4]))
        _ = await pages.more()
        #expect(pages.end == .more)

        #expect(await pages.more() == false)

        #expect(ids(pages) == [1, 2, 3, 4])
        #expect(pages.end == .complete)
    }

    @Test func aRowOnTwoPagesIsKeptOnce() async {
        // A viewing synced between two requests moves every row down by
        // one, so the second page starts with the row the first ended on.
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, _ in
            .success((page == 0 ? [1, 2] : [2, 3]).map { Self.event($0) })
        }

        _ = await pages.more()

        #expect(ids(pages) == [1, 2, 3])
    }

    @Test func aPageThatFailsKeepsTheRowsAndWaitsForTheButton() async {
        let asked = Asked()
        let source = history([1, 2, 3, 4, 5], asked: asked)
        let offline = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            if offline.on { return .failure(.offline) }
            return await source(page, size)
        }

        offline.on = true
        #expect(await pages.more() == false)
        #expect(ids(pages) == [1, 2])
        #expect(pages.end == .failed)

        // Scrolling does not ask again; the rows near the end are still on
        // screen.
        offline.on = false
        #expect(await pages.more() == false)
        #expect(asked.pages == [[0, 2]])

        #expect(await pages.more(retry: true))
        #expect(ids(pages) == [1, 2, 3, 4])
        #expect(pages.end == .more)
        #expect(asked.pages == [[0, 2], [1, 2]])
    }

    @Test func aNewFirstPageStartsOverAndLaterPagesFollowIt() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        _ = await pages.more()

        // A filter was changed: another history altogether.
        let asked = Asked()
        _ = await pages.first(history([11, 12, 13], asked: asked))
        #expect(ids(pages) == [11, 12])

        _ = await pages.more()

        #expect(ids(pages) == [11, 12, 13])
        #expect(asked.pages == [[0, 2], [1, 2]])
        #expect(pages.end == .complete)
    }

    @Test func aReloadReadsAsFarDownAsWasLoadedInWidePages() async {
        let all = (1...30).map { Int64($0) }
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history(all, asked: asked))
        for _ in 0..<5 { _ = await pages.more() }
        #expect(pages.rows.count == 12)

        asked.pages = []
        #expect(await pages.again() == .done)

        // Six pages of two were loaded: two wide pages of eight cover them.
        #expect(asked.pages == [[0, 8], [1, 8]])
        #expect(ids(pages) == Array(all.prefix(16)))
        #expect(pages.end == .more)

        // And the next page is the one after those sixteen rows.
        asked.pages = []
        _ = await pages.more()
        #expect(asked.pages == [[8, 2]])
        #expect(ids(pages) == Array(all.prefix(18)))
    }

    @Test func aReloadThatReachesTheEndIsComplete() async {
        let asked = Asked()
        let before = history([1, 2, 3, 4, 5], asked: asked)
        // One of the five is deleted before the reload.
        let after = history([1, 2, 4, 5], asked: asked)
        let deleted = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            await (deleted.on ? after : before)(page, size)
        }
        _ = await pages.more()
        _ = await pages.more()

        deleted.on = true
        asked.pages = []
        _ = await pages.again()

        #expect(asked.pages == [[0, 8]])
        #expect(ids(pages) == [1, 2, 4, 5])
        #expect(pages.end == .complete)
        #expect(await pages.more() == false)
    }

    @Test func aReloadOfASinglePageAsksForThatPage() async {
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3], asked: asked))

        asked.pages = []
        _ = await pages.again()

        #expect(asked.pages == [[0, 2]])
        #expect(ids(pages) == [1, 2])
    }

    @Test func aFirstPageThatFailsLeavesNothingLoaded() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        _ = await pages.more()

        let loaded = await pages.first { _, _ in .failure(.offline) }

        #expect(loaded == .failed(.offline))
        #expect(ids(pages).isEmpty)
    }

    @Test func aReloadThatFailsLeavesNothingLoadedAndTheNextStartsAtTheFirstPage() async {
        let asked = Asked()
        let source = history([1, 2, 3, 4, 5], asked: asked)
        let offline = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            if offline.on { return .failure(.offline) }
            return await source(page, size)
        }
        _ = await pages.more()

        offline.on = true
        #expect(await pages.again() == .failed(.offline))
        #expect(ids(pages).isEmpty)

        offline.on = false
        asked.pages = []
        #expect(await pages.again() == .done)
        #expect(asked.pages == [[0, 2]])
        #expect(ids(pages) == [1, 2])
    }

    @Test func aPageThatArrivesAfterANewFirstPageIsDropped() async {
        let slow = Gate()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, _ in
            if page > 0 { await slow.pass() }
            return .success([Int64(page * 2 + 1), Int64(page * 2 + 2)].map { Self.event($0) })
        }
        let more = Task { await pages.more() }
        // Until the page has got as far as the gate.
        for _ in 0..<1_000 where pages.end != .loading { await Task.yield() }
        #expect(pages.end == .loading)

        _ = await pages.first(history([11, 12, 13]))
        slow.lift()
        _ = await more.value

        #expect(ids(pages) == [11, 12])
        #expect(pages.end == .more)
    }

    @Test func noPageIsAskedWhileTheRowsAreBeingReplaced() async {
        let slow = Gate()
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        let second = history([11, 12, 13], asked: asked)
        let waiting = Switch()
        let replacing = Task {
            await pages.first { page, size in
                waiting.on = true
                await slow.pass()
                return await second(page, size)
            }
        }
        // Until the first page has got as far as the gate.
        for _ in 0..<1_000 where !waiting.on { await Task.yield() }
        #expect(waiting.on)

        #expect(await pages.more() == false)
        #expect(asked.pages.isEmpty)

        slow.lift()
        _ = await replacing.value
        #expect(ids(pages) == [11, 12])
    }

    @Test func fullPagesOfRowsAlreadyHereEndAtTheButtonNotInALoop() async {
        // Whatever page is asked, the same two rows come back.
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            asked.pages.append([page, size])
            return .success([1, 2].map { Self.event($0) })
        }

        asked.pages = []
        #expect(await pages.more() == false)

        #expect(asked.pages.count == 5)
        #expect(pages.end == .failed)
        #expect(ids(pages) == [1, 2])
    }

    @Test func aFullPageOfRowsAlreadyHereAsksForTheOneAfterItAtOnce() async {
        // Two viewings arrived on top while the first page was on screen.
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, _ in
            .success((page < 2 ? [1, 2] : [3]).map { Self.event($0) })
        }

        #expect(await pages.more())

        #expect(ids(pages) == [1, 2, 3])
        #expect(pages.end == .complete)
    }

    /// Something a test turns on between two requests.
    @MainActor
    private final class Switch {
        var on = false
    }

    private static func event(_ id: Int64) -> WatchEventResponse {
        WatchEventResponse(
            id: id,
            primaryTitle: "Heat",
            rewatch: false,
            titleId: 1,
            watchedAt: Date(timeIntervalSince1970: 1_790_000_000))
    }
}
