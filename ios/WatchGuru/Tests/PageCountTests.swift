import Testing
@testable import WatchGuru

struct PageCountTests {

    /// A list of full pages, its first one in.
    private func opened() -> PageCount {
        var pages = PageCount(size: 2)
        let reload = pages.beginReload()
        let counts1 = pages.endReload(reload, rows: 2)
        #expect(counts1)
        return pages
    }

    @Test func aFullPageMeansMoreAndAShortOneTheEnd() throws {
        var pages = opened()
        #expect(pages.end == .more && pages.next == 1)

        let asked16 = pages.beginPage()
        let full = try #require(asked16)
        #expect(pages.end == .loading && !pages.canAsk)
        let counts2 = pages.endPage(full, rows: 2)
        #expect(counts2)
        #expect(pages.end == .more && pages.next == 2)

        let asked17 = pages.beginPage()
        let short = try #require(asked17)
        let counts3 = pages.endPage(short, rows: 1)
        #expect(counts3)
        #expect(pages.end == .complete)
        let refused13 = pages.beginPage(retry: true)
        #expect(refused13 == nil)
    }

    @Test func afterAFailedPageOnlyTheButtonAsksAgain() throws {
        var pages = opened()
        let asked18 = pages.beginPage()
        let page = try #require(asked18)
        let counts4 = pages.endPage(page, rows: nil)
        #expect(!counts4)
        #expect(pages.end == .failed && pages.next == 1)

        #expect(!pages.canAsk)
        let refused14 = pages.beginPage()
        #expect(refused14 == nil)
        let asked19 = pages.beginPage(retry: true)
        let retried = try #require(asked19)
        let counts5 = pages.endPage(retried, rows: 2)
        #expect(counts5)
        #expect(pages.next == 2)
    }

    @Test func aReloadDropsThePageOnItsWay() throws {
        var pages = opened()
        let asked20 = pages.beginPage()
        let page = try #require(asked20)
        let reload = pages.beginReload()
        let counts6 = pages.endPage(page, rows: 2)
        #expect(!counts6)
        let refused15 = pages.beginPage()
        #expect(refused15 == nil)

        let counts7 = pages.endReload(reload, rows: 2)
        #expect(counts7)
        #expect(pages.canAsk && pages.next == 1)
    }

    @Test func aReloadThatFailsLeavesTheListWhereItWas() throws {
        var pages = opened()
        let asked21 = pages.beginPage()
        let second = try #require(asked21)
        let counts8 = pages.endPage(second, rows: 2)
        #expect(counts8)

        let quiet = pages.beginReload()
        let counts9 = pages.endReload(quiet, rows: nil)
        #expect(counts9)
        #expect(pages.canAsk && pages.next == 2)

        // With a page on its way: the button asks for the one it dropped.
        let asked22 = pages.beginPage()
        _ = try #require(asked22)
        let reload = pages.beginReload()
        let counts10 = pages.endReload(reload, rows: nil)
        #expect(counts10)
        #expect(pages.end == .failed && pages.next == 2)
    }

    @Test func onlyTheNewestReloadCounts() {
        var pages = opened()
        let older = pages.beginReload()
        let newer = pages.beginReload()
        let counts11 = pages.endReload(older, rows: 1)
        #expect(!counts11)
        #expect(!pages.canAsk)
        let counts12 = pages.endReload(newer, rows: 2)
        #expect(counts12)
        #expect(pages.canAsk)
    }
}
