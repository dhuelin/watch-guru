import Testing
@testable import WatchGuru

/// A library refresh that fails or is cut short keeps the rows as they are
/// now, including a removal made while it ran (#373).
struct LibraryReloadTests {

    @Test func refreshingRowsSettleAsContent() {
        guard case .content(let rows) = LibraryModel.settled(ViewState<[Int]>.refreshing([1, 2])) else {
            Issue.record("expected content"); return
        }
        #expect(rows == [1, 2])
    }

    @Test func aRemovalDuringTheRefreshStays() {
        guard case .content(let rows) = LibraryModel.settled(ViewState<[Int]>.content([2])) else {
            Issue.record("expected content"); return
        }
        #expect(rows == [2])
    }

    @Test func removingTheLastTitleDuringTheRefreshStaysEmpty() {
        guard case .empty = LibraryModel.settled(ViewState<[Int]>.empty) else {
            Issue.record("expected empty"); return
        }
    }
}

/// Counts read naturally in every form, from String Catalog plurals (#350).
struct PluralCopyTests {

    @Test func oneEpisodeBeforeLeavesOutTheNumber() {
        #expect(String(localized: "Also mark the \(1) episodes before \("S1 E2")?") == "Also mark the episode before S1 E2?")
        #expect(String(localized: "Also mark the \(3) episodes before \("S1 E4")?") == "Also mark the 3 episodes before S1 E4?")
    }

    @Test func syncCountsAgree() {
        #expect(String(localized: "Added \(1) titles to Trakt") == "Added 1 title to Trakt")
        #expect(String(localized: "Took \(2) titles off your Watchlist") == "Took 2 titles off your Watchlist")
    }
}
