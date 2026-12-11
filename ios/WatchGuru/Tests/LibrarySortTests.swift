import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The Library's sort and search (#228).
struct LibrarySortTests {

    private func item(_ id: Int64, _ name: String, rating: Double? = nil, released: Date? = nil) -> WatchlistItemResponse {
        WatchlistItemResponse(
            addedAt: .now,
            favorite: false,
            id: id,
            priority: 0,
            status: .watchlist,
            title: TitleResponse(
                availability: [],
                genres: [],
                id: id,
                primaryTitle: name,
                providerId: id,
                releaseDate: released,
                titleType: .movie
            ),
            userRating: rating
        )
    }

    private var items: [WatchlistItemResponse] {
        [
            item(1, "Severance", rating: 9, released: Date(timeIntervalSince1970: 1_650_000_000)),
            item(2, "alien", released: Date(timeIntervalSince1970: 300_000_000)),
            item(3, "Dune", rating: 7),
        ]
    }

    @Test func recentlyAddedKeepsTheServersOrder() {
        #expect(LibrarySort.recentlyAdded.sorted(items).map(\.id) == [1, 2, 3])
    }

    @Test func titleIgnoresCase() {
        #expect(LibrarySort.title.sorted(items).map(\.id) == [2, 3, 1])
    }

    @Test func ratedFirstThenUnrated() {
        #expect(LibrarySort.rating.sorted(items).map(\.id) == [1, 3, 2])
    }

    @Test func newestReleaseFirstThenUndated() {
        let reordered = [items[2], items[1], items[0]]
        #expect(LibrarySort.releaseDate.sorted(reordered).map(\.id) == [1, 2, 3])
    }

    @Test func searchMatchesPartOfTheTitleInAnyCase() {
        #expect(LibrarySort.title.arranged(items, query: "LIE").map(\.id) == [2])
        #expect(LibrarySort.title.arranged(items, query: "  ").count == 3)
        #expect(LibrarySort.title.arranged(items, query: "xyz").isEmpty)
    }
}
