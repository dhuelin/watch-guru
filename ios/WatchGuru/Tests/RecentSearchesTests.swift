import Testing
import WatchGuruAPI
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

/// Search scopes narrow what is shown (#227).
struct SearchScopeTests {

    private func hit(_ id: Int64, _ type: SearchHit.TitleType) -> SearchHit {
        SearchHit(providerId: id, title: "T\(id)", titleType: type)
    }

    @Test func allKeepsEverything() {
        let list = ViewState<[SearchHit]>.content([hit(1, .movie), hit(2, .tvSeries)])
        #expect(SearchModel.narrow(list, to: .all).value?.count == 2)
    }

    @Test func filmsKeepsFilms() {
        let list = ViewState<[SearchHit]>.content([hit(1, .movie), hit(2, .tvSeries)])
        #expect(SearchModel.narrow(list, to: .films).value?.map(\.providerId) == [1])
    }

    @Test func animeKeepsAnime() {
        var anime = hit(3, .tvSeries)
        anime.anime = true
        let list = ViewState<[SearchHit]>.content([hit(1, .movie), hit(2, .tvSeries), anime])
        #expect(SearchModel.narrow(list, to: .anime).value?.map(\.providerId) == [3])
    }

    @Test func nothingInScopeIsEmptyOnlyOnceLoaded() {
        let films = [hit(1, .movie)]
        if case .empty = SearchModel.narrow(.content(films), to: .series) {} else { Issue.record("expected empty") }
        if case .loading = SearchModel.narrow(.refreshing(films), to: .series) {} else { Issue.record("expected loading") }
    }
}
