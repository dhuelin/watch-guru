import Testing
@testable import WatchGuru

/// The recent searches offered under an empty search box (#227).
struct RecentSearchesTests {

    @Test func newestFirstWithoutDuplicates() {
        let list = RecentSearches.adding("severance", to: ["Lost", "Severance", "Fringe"])
        #expect(list == ["severance", "Lost", "Fringe"])
    }

    @Test func ignoresTooShortQueries() {
        #expect(RecentSearches.adding(" a ", to: ["Lost"]) == ["Lost"])
    }

    @Test func capsTheList() {
        let full = (1...RecentSearches.limit).map { "Show \($0)" }
        let list = RecentSearches.adding("New", to: full)
        #expect(list.count == RecentSearches.limit)
        #expect(list.first == "New")
    }

    @Test func roundTripsThroughStorage() {
        let list = ["Lost", "Fringe"]
        #expect(RecentSearches.load(RecentSearches.encode(list)) == list)
        #expect(RecentSearches.load("").isEmpty)
    }
}
