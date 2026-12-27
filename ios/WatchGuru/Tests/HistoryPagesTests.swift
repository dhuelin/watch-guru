import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// History goes on past its first page, a page at a time (#408).
///
/// Two rows a page unless a test says otherwise, so a reload's wide page is
/// eight.
@MainActor
struct HistoryPagesTests {

    /// What was asked for, in order: page and size.
    @MainActor
    private final class Asked {
        var pages: [[Int]] = []
    }

    /// Something a test turns on between two requests.
    @MainActor
    private final class Switch {
        var on = false
    }

    /// Holds an answer back until the test lets it go.
    @MainActor
    private final class Gate {
        private var open = false
        private var waiting: [CheckedContinuation<Void, Never>] = []
        /// Whether an answer has got as far as the gate.
        private(set) var reached = false

        func pass() async {
            reached = true
            if open { return }
            await withCheckedContinuation { waiting.append($0) }
        }

        func lift() {
            open = true
            waiting.forEach { $0.resume() }
            waiting = []
        }

        /// Lets the other task run until its answer is held here.
        func untilReached() async {
            for _ in 0..<1_000 where !reached { await Task.yield() }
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

    private func shown(_ pages: HistoryPages) -> [Int64] {
        pages.shown.map(\.id)
    }

    // MARK: Page after page

    @Test func theNextPageIsAddedUnderTheFirst() async {
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)

        let first = await pages.first(history([1, 2, 3, 4, 5], asked: asked))
        #expect(first == .done)
        #expect(ids(pages) == [1, 2])
        #expect(pages.end == .more)

        let second = await pages.more()
        #expect(second)
        #expect(ids(pages) == [1, 2, 3, 4])
        #expect(pages.end == .more)

        let third = await pages.more()
        #expect(third)
        #expect(ids(pages) == [1, 2, 3, 4, 5])
        #expect(pages.end == .complete)
        #expect(asked.pages == [[0, 2], [1, 2], [2, 2]])
    }

    @Test func nothingIsAskedOnceEverythingIsHere() async {
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1], asked: asked))
        #expect(pages.end == .complete)

        let scrolled = await pages.more()
        let retried = await pages.more(retry: true)

        #expect(!scrolled)
        #expect(!retried)
        #expect(asked.pages == [[0, 2]])
    }

    @Test func anEmptyPageEndsAHistoryOfExactlyTwoPages() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4]))
        _ = await pages.more()
        #expect(pages.end == .more)

        let added = await pages.more()

        #expect(!added)
        #expect(ids(pages) == [1, 2, 3, 4])
        #expect(pages.end == .complete)
    }

    @Test func aRowOnTwoPagesIsKeptOnce() async {
        // A viewing synced between two requests moves every row down by
        // one, so the second page starts with the row the first ended on.
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, _ in
            let ids: [Int64] = page == 0 ? [1, 2] : [2, 3]
            return .success(ids.map { Self.event($0) })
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
        let failed = await pages.more()
        #expect(!failed)
        #expect(ids(pages) == [1, 2])
        #expect(pages.end == .failed)

        // Scrolling does not ask again; the rows near the end are still on
        // screen.
        offline.on = false
        let scrolled = await pages.more()
        #expect(!scrolled)
        #expect(asked.pages == [[0, 2]])

        let retried = await pages.more(retry: true)
        #expect(retried)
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

    // MARK: Reading the list again

    @Test func aReloadReadsAsFarDownAsWasLoadedInWidePages() async {
        let all = (1...30).map { Int64($0) }
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history(all, asked: asked))
        for _ in 0..<5 { _ = await pages.more() }
        #expect(pages.rows.count == 12)

        asked.pages = []
        let reloaded = await pages.again()

        // Six pages of two were loaded: two wide pages of eight cover them.
        #expect(reloaded == .done)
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
            if deleted.on { return await after(page, size) }
            return await before(page, size)
        }
        _ = await pages.more()
        _ = await pages.more()

        deleted.on = true
        asked.pages = []
        _ = await pages.again()

        #expect(asked.pages == [[0, 8]])
        #expect(ids(pages) == [1, 2, 4, 5])
        #expect(pages.end == .complete)
        let added = await pages.more()
        #expect(!added)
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

    @Test func aRowOnTwoWidePagesOfAReloadIsKeptOnce() async {
        let before = history((1...30).map { Int64($0) })
        let moved = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            if !moved.on { return await before(page, size) }
            // A viewing arrived between the two wide pages: the second
            // starts with row 8 again.
            let ids: [Int64] = page == 0 ? Array(1...8) : Array(8...15)
            return .success(ids.map { Self.event($0) })
        }
        for _ in 0..<5 { _ = await pages.more() }

        moved.on = true
        _ = await pages.again()

        #expect(ids(pages) == Array(1...15))
    }

    @Test func aReloadStopsAtItsCap() async {
        // One row a page, and a history that never ends.
        let asked = Asked()
        let pages = HistoryPages(pageSize: 1)
        _ = await pages.first { page, size in
            asked.pages.append([page, size])
            return .success((1...size).map { Self.event(Int64(page * size + $0)) })
        }
        for _ in 0..<120 { _ = await pages.more() }
        #expect(pages.rows.count == 121)

        asked.pages = []
        _ = await pages.again()

        // Twenty-five wide pages of four rows, not the thirty-one it would
        // take.
        #expect(asked.pages.count == 25)
        #expect(pages.rows.count == 100)
        #expect(pages.end == .more)

        asked.pages = []
        _ = await pages.more()
        #expect(asked.pages == [[100, 1]])
    }

    @Test func aReloadThatFailsKeepsWhatWasLoadedAndTheNextPageFollowsIt() async {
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
        let reloaded = await pages.again()
        #expect(reloaded == .failed(.offline))
        #expect(ids(pages) == [1, 2, 3, 4])
        #expect(pages.end == .more)

        offline.on = false
        asked.pages = []
        let added = await pages.more()
        #expect(added)
        #expect(asked.pages == [[2, 2]])
        #expect(ids(pages) == [1, 2, 3, 4, 5])
    }

    @Test func aReloadOfASinglePageThatFailsKeepsThatPage() async {
        let source = history([1, 2, 3])
        let offline = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            if offline.on { return .failure(.offline) }
            return await source(page, size)
        }

        offline.on = true
        let reloaded = await pages.again()

        #expect(reloaded == .failed(.offline))
        #expect(ids(pages) == [1, 2])
        #expect(pages.end == .more)
    }

    @Test func thePageAfterAReloadOfASinglePageIsTheSecond() async {
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5], asked: asked))
        _ = await pages.again()

        asked.pages = []
        let added = await pages.more()

        #expect(added)
        #expect(asked.pages == [[1, 2]])
        #expect(ids(pages) == [1, 2, 3, 4])
    }

    @Test func aFirstPageThatFoundNothingIsLoadedAllTheSame() async {
        let pages = HistoryPages(pageSize: 2)

        _ = await pages.first(history([]))

        #expect(pages.isLoaded)
        #expect(pages.end == .complete)
    }

    // MARK: A first page that fails

    @Test func aFirstPageThatFailsLeavesNothingLoaded() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        _ = await pages.more()

        let loaded = await pages.first { _, _ in .failure(.offline) }

        #expect(loaded == .failed(.offline))
        #expect(ids(pages).isEmpty)
    }

    @Test func aFirstPageThatFailsStillDecidesWhatAReloadAsks() async {
        let asked = Asked()
        let series = history([11, 12, 13], asked: asked)
        let online = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3]))
        // A filter was changed, and its first page failed.
        _ = await pages.first { page, size in
            if online.on { return await series(page, size) }
            return .failure(.offline)
        }

        online.on = true
        let reloaded = await pages.again()

        #expect(reloaded == .done)
        #expect(asked.pages == [[0, 2]])
        #expect(ids(pages) == [11, 12])
    }

    // MARK: Answers that arrive late

    @Test func aPageThatArrivesAfterANewFirstPageIsDropped() async {
        let slow = Gate()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, _ in
            if page > 0 { await slow.pass() }
            return .success([Int64(page * 2 + 1), Int64(page * 2 + 2)].map { Self.event($0) })
        }
        let more = Task { await pages.more() }
        await slow.untilReached()
        #expect(pages.end == .loading)

        _ = await pages.first(history([11, 12, 13]))
        slow.lift()
        _ = await more.value

        #expect(ids(pages) == [11, 12])
        #expect(pages.end == .more)
    }

    @Test func aFirstPageOvertakenByANewerOneIsReplaced() async {
        let slow = Gate()
        let films = history([1, 2, 3])
        let pages = HistoryPages(pageSize: 2)
        let old = Task {
            await pages.first { page, size in
                await slow.pass()
                return await films(page, size)
            }
        }
        await slow.untilReached()

        let newer = await pages.first(history([11, 12, 13]))
        slow.lift()
        let overtaken = await old.value

        #expect(newer == .done)
        #expect(overtaken == .replaced)
        #expect(ids(pages) == [11, 12])
        let added = await pages.more()
        #expect(added)
        #expect(ids(pages) == [11, 12, 13])
    }

    @Test func aFirstPageThatFailsAfterANewerOneLoadedLeavesTheNewerRows() async {
        let slow = Gate()
        let pages = HistoryPages(pageSize: 2)
        let old = Task {
            await pages.first { _, _ in
                await slow.pass()
                return .failure(.offline)
            }
        }
        await slow.untilReached()

        _ = await pages.first(history([11, 12, 13]))
        slow.lift()
        let overtaken = await old.value

        #expect(overtaken == .replaced)
        #expect(ids(pages) == [11, 12])
        #expect(pages.end == .more)
    }

    @Test func aReloadOvertakenByANewFirstPageStopsAndLeavesTheNewRows() async {
        let slow = Gate()
        let hold = Switch()
        let source = history((1...30).map { Int64($0) })
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            if hold.on, page == 1 { await slow.pass() }
            return await source(page, size)
        }
        for _ in 0..<5 { _ = await pages.more() }
        hold.on = true
        let reload = Task { await pages.again() }
        await slow.untilReached()

        _ = await pages.first(history([101, 102, 103]))
        slow.lift()
        let overtaken = await reload.value

        #expect(overtaken == .replaced)
        #expect(ids(pages) == [101, 102])
    }

    @Test func aReloadThatFailsAfterANewFirstPageLoadedIsReplacedToo() async {
        let slow = Gate()
        let hold = Switch()
        let source = history([1, 2, 3, 4, 5])
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            guard hold.on else { return await source(page, size) }
            await slow.pass()
            return .failure(.offline)
        }
        _ = await pages.more()
        hold.on = true
        let reload = Task { await pages.again() }
        await slow.untilReached()

        _ = await pages.first(history([11, 12, 13]))
        slow.lift()
        let overtaken = await reload.value

        #expect(overtaken == .replaced)
        #expect(ids(pages) == [11, 12])
    }

    @Test func aReloadThatOvertakesTheFirstPageOfAnotherFilterAndFailsKeepsNoRowsOfTheOldOne() async {
        let slow = Gate()
        let films = history([11, 12, 13, 14, 15])
        let later = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        _ = await pages.more()

        // A filter was changed. Its first page is on its way when the reload
        // after a delete begins, and that reload fails.
        let first = Task {
            await pages.first { page, size in
                if later.on { return .failure(.offline) }
                later.on = true
                await slow.pass()
                return await films(page, size)
            }
        }
        await slow.untilReached()

        let reloaded = await pages.again()
        slow.lift()
        _ = await first.value

        // Not the rows of the old filter under the new one.
        #expect(reloaded == .failed(.offline))
        #expect(ids(pages).isEmpty)
        #expect(!pages.isLoaded)
    }

    @Test func aReloadThatFailsWhileAPageIsOnItsWayLeavesNoSpinner() async {
        let slow = Gate()
        let offline = Switch()
        let source = history([1, 2, 3, 4, 5])
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            if offline.on { return .failure(.offline) }
            if page > 0 { await slow.pass() }
            return await source(page, size)
        }
        let more = Task { await pages.more() }
        await slow.untilReached()
        #expect(pages.end == .loading)

        offline.on = true
        let reloaded = await pages.again()
        slow.lift()
        _ = await more.value

        #expect(reloaded == .failed(.offline))
        #expect(pages.end == .more)
        #expect(ids(pages) == [1, 2])
        offline.on = false
        let added = await pages.more()
        #expect(added)
        #expect(ids(pages) == [1, 2, 3, 4])
    }

    @Test func noPageIsAskedWhileTheRowsAreBeingReplaced() async {
        let slow = Gate()
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        let second = history([11, 12, 13], asked: asked)
        let replacing = Task {
            await pages.first { page, size in
                await slow.pass()
                return await second(page, size)
            }
        }
        await slow.untilReached()

        let added = await pages.more()
        #expect(!added)
        #expect(asked.pages.isEmpty)

        slow.lift()
        _ = await replacing.value
        #expect(ids(pages) == [11, 12])
    }

    @Test func noPageIsAskedWhileAReloadIsOnItsWay() async {
        let slow = Gate()
        let asked = Asked()
        let source = history([1, 2, 3, 4, 5], asked: asked)
        let hold = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            // Only the reload's own request waits.
            if hold.on, page == 0 { await slow.pass() }
            return await source(page, size)
        }
        hold.on = true
        let reload = Task { await pages.again() }
        await slow.untilReached()

        asked.pages = []
        let added = await pages.more()
        #expect(!added)
        #expect(asked.pages.isEmpty)

        slow.lift()
        _ = await reload.value
        #expect(ids(pages) == [1, 2])
    }

    @Test func noPageIsAskedAfterAFirstPageFailed() async {
        let asked = Asked()
        let films = history([11, 12, 13], asked: asked)
        let offline = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        // A filter was changed, and its first page failed: the error page is up.
        offline.on = true
        _ = await pages.first { page, size in
            if offline.on { return .failure(.offline) }
            return await films(page, size)
        }

        offline.on = false
        let scrolled = await pages.more()
        let retried = await pages.more(retry: true)

        #expect(!scrolled)
        #expect(!retried)
        #expect(asked.pages.isEmpty)
        #expect(ids(pages).isEmpty)
    }

    @Test func eachPageAskedForCountsOnceTheRetryToo() async {
        let source = history([1, 2, 3, 4, 5])
        let offline = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            if offline.on { return .failure(.offline) }
            return await source(page, size)
        }
        #expect(pages.asks == 0)

        offline.on = true
        _ = await pages.more()
        #expect(pages.asks == 1)
        // Refused after a page failed: no spinner, so no new one.
        _ = await pages.more()
        #expect(pages.asks == 1)

        offline.on = false
        _ = await pages.more(retry: true)
        #expect(pages.asks == 2)
    }

    // MARK: A list that moves while it is read

    @Test func fullPagesOfRowsAlreadyHereEndAtTheButtonNotInALoop() async {
        // Whatever page is asked, the same two rows come back.
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            asked.pages.append([page, size])
            let ids: [Int64] = [1, 2]
            return .success(ids.map { Self.event($0) })
        }

        asked.pages = []
        let added = await pages.more()

        #expect(!added)
        #expect(asked.pages.count == 5)
        #expect(pages.end == .failed)
        #expect(ids(pages) == [1, 2])
    }

    @Test func aFullPageOfRowsAlreadyHereAsksForTheOneAfterItAtOnce() async {
        // Two viewings arrived on top while the first page was on screen.
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, _ in
            let ids: [Int64] = page < 2 ? [1, 2] : [3]
            return .success(ids.map { Self.event($0) })
        }

        let added = await pages.more()

        #expect(added)
        #expect(ids(pages) == [1, 2, 3])
        #expect(pages.end == .complete)
    }

    @Test func theButtonAfterRepeatedPagesCarriesOnWhereTheyStopped() async {
        // Ten viewings arrived on top: pages 1 to 5 hold rows that are here.
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { page, size in
            asked.pages.append([page, size])
            let ids: [Int64] = page < 6 ? [1, 2] : [3, 4]
            return .success(ids.map { Self.event($0) })
        }
        let scrolled = await pages.more()
        #expect(!scrolled)
        #expect(pages.end == .failed)

        asked.pages = []
        let retried = await pages.more(retry: true)

        #expect(retried)
        #expect(asked.pages == [[6, 2]])
        #expect(ids(pages) == [1, 2, 3, 4])
    }

    // MARK: Rows being deleted

    @Test func aRowBeingDeletedStaysHiddenThroughTheNextPageAndAReload() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        pages.hide(1)
        pages.hide(2)
        #expect(shown(pages).isEmpty)

        _ = await pages.more()
        #expect(shown(pages) == [3, 4])

        _ = await pages.again()
        #expect(shown(pages) == [3, 4, 5])
        #expect(ids(pages) == [1, 2, 3, 4, 5])
    }

    @Test func aDeleteThatFailsPutsTheRowBackWhereItWas() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        _ = await pages.more()
        pages.hide(3)
        #expect(shown(pages) == [1, 2, 4])

        pages.unhide(3)

        #expect(shown(pages) == [1, 2, 3, 4])
    }

    @Test func aDeleteThatFailsBringsBackItsOwnRowOnly() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4, 5]))
        pages.hide(1) // sent to the server, not answered
        pages.hide(2) // sent too, and refused

        pages.unhide(2)

        #expect(shown(pages) == [2])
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
