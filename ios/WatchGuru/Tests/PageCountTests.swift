import Testing
@testable import WatchGuru

struct PageCountTests {

    /// A list of full pages, its first one in.
    private func opened() -> PageCount {
        var pages = PageCount(size: 2)
        let reload = pages.beginReload()
        let counts = pages.endReload(reload, rows: 2)
        #expect(counts)
        return pages
    }

    @Test func aFullPageMeansMoreAndAShortOneTheEnd() throws {
        var pages = opened()
        #expect(pages.end == .more && pages.next == 1)

        let asked = pages.beginPage()
        let full = try #require(asked)
        #expect(pages.end == .loading && !pages.canAsk)
        let counts = pages.endPage(full, rows: 2)
        #expect(counts)
        #expect(pages.end == .more && pages.next == 2)

        let askedNext = pages.beginPage()
        let short = try #require(askedNext)
        let countsToo = pages.endPage(short, rows: 1)
        #expect(countsToo)
        #expect(pages.end == .complete)
        let refused = pages.beginPage(retry: true)
        #expect(refused == nil)
    }

    @Test func afterAFailedPageOnlyTheButtonAsksAgain() throws {
        var pages = opened()
        let asked = pages.beginPage()
        let page = try #require(asked)
        let counts = pages.endPage(page, rows: nil)
        #expect(!counts)
        #expect(pages.end == .failed && pages.next == 1)

        #expect(!pages.canAsk)
        let refused = pages.beginPage()
        #expect(refused == nil)
        let askedNext = pages.beginPage(retry: true)
        let retried = try #require(askedNext)
        let countsToo = pages.endPage(retried, rows: 2)
        #expect(countsToo)
        #expect(pages.next == 2)
    }

    @Test func aReloadDropsThePageOnItsWay() throws {
        var pages = opened()
        let asked = pages.beginPage()
        let page = try #require(asked)
        let reload = pages.beginReload()
        let counts = pages.endPage(page, rows: 2)
        #expect(!counts)
        let refused = pages.beginPage()
        #expect(refused == nil)

        let countsToo = pages.endReload(reload, rows: 2)
        #expect(countsToo)
        #expect(pages.canAsk && pages.next == 1)
    }

    @Test func aReloadThatFailsLeavesTheListWhereItWas() throws {
        var pages = opened()
        let asked = pages.beginPage()
        let second = try #require(asked)
        let counts = pages.endPage(second, rows: 2)
        #expect(counts)

        let quiet = pages.beginReload()
        let countsToo = pages.endReload(quiet, rows: nil)
        #expect(countsToo)
        #expect(pages.canAsk && pages.next == 2)

        // With a page on its way: the button asks for the one it dropped.
        let askedNext = pages.beginPage()
        _ = try #require(askedNext)
        let reload = pages.beginReload()
        let countsThird = pages.endReload(reload, rows: nil)
        #expect(countsThird)
        #expect(pages.end == .failed && pages.next == 2)
    }

    @Test func onlyTheNewestReloadCounts() {
        var pages = opened()
        let older = pages.beginReload()
        let newer = pages.beginReload()
        let counts = pages.endReload(older, rows: 1)
        #expect(!counts)
        #expect(!pages.canAsk)
        let countsToo = pages.endReload(newer, rows: 2)
        #expect(countsToo)
        #expect(pages.canAsk)
    }
}
