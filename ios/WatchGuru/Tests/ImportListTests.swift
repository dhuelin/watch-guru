import Testing
@testable import WatchGuru

/// Rows the server marks for one of the user's lists (#256).
struct ImportListTests {

    @Test func readsTheListNameFromTheReference() {
        #expect(ImportModel.listName(of: "list:Best%20of%3A%202024%20%2B%20more:imdb:tt1") == "Best of: 2024 + more")
        #expect(ImportModel.listName(of: "watchlist:imdb:tt1") == nil)
        #expect(ImportModel.listName(of: "list:broken") == nil)
    }
}
