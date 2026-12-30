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

    /// What was asked for, in order: the row to go on from (0: none) and how
    /// many.
    @MainActor
    private final class Asked {
        var pages: [[Int64]] = []
        func note(_ after: WatchEventResponse?, _ size: Int) {
            pages.append([after?.id ?? 0, Int64(size)])
        }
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

    /// A history of these viewings, newest first, handed out from the row after the
    /// last one seen.
    private func history(_ ids: [Int64], asked: Asked = Asked()) -> HistoryPages.Fetch {
        { after, size in
            asked.note(after, size)
            let from = after.flatMap { ids.firstIndex(of: $0.id) }.map { $0 + 1 } ?? 0
            return .success(ids.dropFirst(from).prefix(size).map { Self.event($0) })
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
        #expect(asked.pages == [[0, 2], [2, 2], [4, 2]])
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
        // Row 2 has a new date since: the server starts again a moment
        // before the old one.
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { after, _ in
            let ids: [Int64] = after == nil ? [1, 2] : [2, 3]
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
        _ = await pages.first { after, size in
            if offline.on { return .failure(.offline) }
            return await source(after, size)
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
        #expect(asked.pages == [[0, 2], [2, 2]])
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
        #expect(asked.pages == [[0, 2], [12, 2]])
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
        #expect(asked.pages == [[0, 8], [8, 8]])
        #expect(ids(pages) == Array(all.prefix(16)))
        #expect(pages.end == .more)

        // And the next page is the one after those sixteen rows.
        asked.pages = []
        _ = await pages.more()
        #expect(asked.pages == [[16, 2]])
        #expect(ids(pages) == Array(all.prefix(18)))
    }

    @Test func aReloadThatReachesTheEndIsComplete() async {
        let asked = Asked()
        let before = history([1, 2, 3, 4, 5], asked: asked)
        // One of the five is deleted before the reload.
        let left = history([1, 2, 4, 5], asked: asked)
        let deleted = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { after, size in
            if deleted.on { return await left(after, size) }
            return await before(after, size)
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
        _ = await pages.first { after, size in
            if !moved.on { return await before(after, size) }
            // The second wide page starts with row 8 again.
            let ids: [Int64] = after == nil ? Array(1...8) : Array(8...15)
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
        _ = await pages.first { after, size in
            asked.note(after, size)
            let from = after?.id ?? 0
            return .success((1...Int64(size)).map { Self.event(from + $0) })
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
        _ = await pages.first { after, size in
            if offline.on { return .failure(.offline) }
            return await source(after, size)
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
        #expect(asked.pages == [[4, 2]])
        #expect(ids(pages) == [1, 2, 3, 4, 5])
    }

    @Test func aRefreshThatFailsKeepsTheListAndItsDepthAndOneThatWorksStartsOver() async {
        let source = history([1, 2, 3, 4, 5])
        let offline = Switch()
        let pages = HistoryPages(pageSize: 2)
        let fetch: HistoryPages.Fetch = { after, size in
            if offline.on { return .failure(.offline) }
            return await source(after, size)
        }
        _ = await pages.first(fetch)
        _ = await pages.more()

        offline.on = true
        let failed = await pages.refresh(fetch)
        #expect(failed == .failed(.offline))
        #expect(pages.isLoaded)
        #expect(ids(pages) == [1, 2, 3, 4])
        #expect(pages.end == .more)

        offline.on = false
        let refreshed = await pages.refresh(fetch)
        #expect(refreshed == .done)
        #expect(ids(pages) == [1, 2])
    }

    @Test func aRefreshAfterTheFirstPageOfOtherFiltersFailedHasNoListToKeep() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3]))
        _ = await pages.first { _, _ in .failure(.offline) }

        _ = await pages.refresh { _, _ in .failure(.offline) }

        #expect(!pages.isLoaded)
        #expect(ids(pages).isEmpty)
    }

    @Test func theAnswerToACorrectionGoesIntoItsOwnRow() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3]))
        var corrected = pages.rows[1]
        corrected.note = "Better the second time"

        pages.correct(corrected)

        #expect(ids(pages) == [1, 2])
        #expect(pages.rows[1] == corrected)
    }

    @Test func aCorrectedDateMovesItsRowAndTheNextPageGoesOnAsBefore() async {
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first(history([1, 2, 3, 4]))
        var moved = pages.rows[1]
        moved.watchedAt = pages.rows[0].watchedAt.addingTimeInterval(3600)

        pages.correct(moved)
        #expect(ids(pages) == [2, 1])

        _ = await pages.more()
        #expect(ids(pages) == [2, 1, 3, 4])
    }

    @Test func aReloadOfASinglePageThatFailsKeepsThatPage() async {
        let source = history([1, 2, 3])
        let offline = Switch()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { after, size in
            if offline.on { return .failure(.offline) }
            return await source(after, size)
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
        #expect(asked.pages == [[2, 2]])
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
        _ = await pages.first { after, size in
            if online.on { return await series(after, size) }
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
        _ = await pages.first { after, _ in
            if after != nil { await slow.pass() }
            let from = after?.id ?? 0
            return .success([from + 1, from + 2].map { Self.event($0) })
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
            await pages.first { after, size in
                await slow.pass()
                return await films(after, size)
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
        _ = await pages.first { after, size in
            if hold.on, after != nil { await slow.pass() }
            return await source(after, size)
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
        _ = await pages.first { after, size in
            guard hold.on else { return await source(after, size) }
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
            await pages.first { after, size in
                if later.on { return .failure(.offline) }
                later.on = true
                await slow.pass()
                return await films(after, size)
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
        _ = await pages.first { after, size in
            if offline.on { return .failure(.offline) }
            if after != nil { await slow.pass() }
            return await source(after, size)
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
            await pages.first { after, size in
                await slow.pass()
                return await second(after, size)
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
        _ = await pages.first { after, size in
            // Only the reload's own request waits.
            if hold.on, after == nil { await slow.pass() }
            return await source(after, size)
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
        _ = await pages.first { after, size in
            if offline.on { return .failure(.offline) }
            return await films(after, size)
        }

        offline.on = false
        let scrolled = await pages.more()
        let retried = await pages.more(retry: true)

        #expect(!scrolled)
        #expect(!retried)
        #expect(asked.pages.isEmpty)
        #expect(ids(pages).isEmpty)
    }

    // MARK: A list that moves while it is read

    @Test func fullPagesOfRowsAlreadyHereEndAtTheButtonNotInALoop() async {
        // Whatever is asked, the same two rows come back.
        let asked = Asked()
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { after, size in
            asked.note(after, size)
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
        // Row 2 was deleted, and shared its moment with the others: the
        // server starts at the first of that moment.
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { after, _ in
            let ids: [Int64] = after == nil ? [1, 2] : after?.id == 2 ? [2, 1] : [3]
            return .success(ids.map { Self.event($0) })
        }

        let added = await pages.more()

        #expect(added)
        #expect(ids(pages) == [1, 2, 3])
        #expect(pages.end == .complete)
    }

    @Test func theButtonAfterRepeatedPagesCarriesOnWhereTheyStopped() async {
        let asked = Asked()
        let stuck = Switch()
        stuck.on = true
        let pages = HistoryPages(pageSize: 2)
        _ = await pages.first { after, size in
            asked.note(after, size)
            let ids: [Int64] = stuck.on ? [1, 2] : [3, 4]
            return .success(ids.map { Self.event($0) })
        }
        let scrolled = await pages.more()
        #expect(!scrolled)
        #expect(pages.end == .failed)

        stuck.on = false
        asked.pages = []
        let retried = await pages.more(retry: true)

        #expect(retried)
        #expect(asked.pages == [[2, 2]])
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
