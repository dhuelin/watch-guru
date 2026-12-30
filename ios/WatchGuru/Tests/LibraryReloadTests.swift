import Testing
import WatchGuruAPI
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

/// A long press in the Library reaches all five statuses (#458).
@MainActor
struct LibraryStatusMenuTests {

    @Test func theSubmenuHoldsAllFiveWithTheCurrentOneTicked() throws {
        var chosen: [UpdateWatchlistItem.Status] = []
        let items = libraryStatusMenuItems(current: .watching, isSeries: true) { chosen.append($0) }

        #expect(items.map(\.title) == ["Mark all episodes watched", "Status"])
        let submenu = try #require(items.last)
        #expect(submenu.detail == "Watching")
        #expect(submenu.choices.map(\.title) == ["Watchlist", "Watching", "Watched", "On hold", "Dropped"])
        #expect(submenu.choices.filter(\.isChosen).map(\.title) == ["Watching"])

        // The ticked one again changes nothing.
        submenu.choices.forEach { $0.action() }
        #expect(chosen == [.watchlist, .completed, .onHold, .dropped])
        items.first?.action()
        #expect(chosen.last == .completed)
    }

    @Test func aWatchedTitleIsNotOfferedAsWatchedAgain() {
        let items = libraryStatusMenuItems(current: .completed, isSeries: false) { _ in }
        #expect(items.map(\.title) == ["Status"])
    }

    /// One the server learned about after this build (#438): none is ticked.
    @Test func anUnknownStatusTicksNothing() {
        let items = libraryStatusMenuItems(current: .unknownDefaultOpenApi, isSeries: false) { _ in }
        #expect(items.last?.choices.count == 5)
        #expect(items.last?.choices.contains(where: \.isChosen) == false)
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
