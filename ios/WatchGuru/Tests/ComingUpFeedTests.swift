import Foundation
import Testing
@testable import WatchGuru

/// The Coming up widget's feed and the widgets' artwork (#281).
struct ComingUpFeedTests {

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Zurich")!
        return calendar
    }

    private func release(_ day: String, title: String = "Severance") -> ComingUpFeed.Release {
        ComingUpFeed.Release(
            titleId: 1, title: title, episodeLine: "S02E05", day: day,
            serviceName: nil, badge: nil, artwork: nil
        )
    }

    private func date(_ text: String) -> Date {
        ComingUpFeed.date(of: text, calendar: calendar)!
    }

    @Test("a day survives being written and read back")
    func dayRoundTrips() {
        let day = date("2026-12-13")
        #expect(ComingUpFeed.dayString(day, calendar: calendar) == "2026-12-13")
        #expect(ComingUpFeed.date(of: "not a day", calendar: calendar) == nil)
    }

    @Test("what aired before the entry's day drops off; that day stays")
    func upcomingDropsThePast() {
        let feed = ComingUpFeed(
            releases: [release("2026-12-12", title: "A"), release("2026-12-13", title: "B"), release("2026-12-20", title: "C")],
            storedAt: .now
        )
        // An evening, not midnight: the whole of today still counts.
        let evening = date("2026-12-13").addingTimeInterval(21 * 60 * 60)
        #expect(feed.upcoming(from: evening, calendar: calendar).map(\.title) == ["B", "C"])
        #expect(feed.upcoming(from: date("2026-12-21"), calendar: calendar).isEmpty)
    }

    @Test("a written feed reads back as it was written")
    func roundTrips() {
        let store = ComingUpFeedStore(
            directory: URL.temporaryDirectory.appending(path: "coming-up-\(UUID().uuidString)")
        )
        let feed = ComingUpFeed(releases: [release("2026-12-13")], storedAt: Date(timeIntervalSince1970: 0))
        #expect(store.read() == nil)
        store.write(feed)
        #expect(store.read() == feed)
        store.clear()
        #expect(store.read() == nil)
    }

    @Test("an Up Next feed written before artwork existed still reads")
    func oldFeedDecodes() throws {
        let json = """
        {"entries":[{"titleId":1,"episodeId":2,"title":"Severance","episodeCode":"S2E4",
        "watchedEpisodes":13,"airedEpisodes":19}],"storedAt":0}
        """
        let feed = try JSONDecoder().decode(WidgetFeed.self, from: Data(json.utf8))
        #expect(feed.entries.first?.poster == nil)
        #expect(feed.entries.first?.progress == 13.0 / 19.0)
    }

    @Test("artwork is named after its URL and its size")
    func artworkNames() {
        let url = URL(string: "https://image.tmdb.org/t/p/w342/abc123.jpg")!
        #expect(WidgetArtwork.name(for: url, size: .poster) == "p2-abc123.jpg")
        #expect(WidgetArtwork.name(for: url, size: .still) == "s2-abc123.jpg")
        #expect(WidgetArtwork.sourceURL(for: url, size: .still).absoluteString
            == "https://image.tmdb.org/t/p/w780/abc123.jpg")
        #expect(WidgetArtwork.name(for: URL(string: "https://example.com/")!, size: .poster) == nil)
    }

    @Test("pruning keeps only the files a feed names")
    func pruneKeepsNamed() throws {
        let artwork = WidgetArtwork(
            directory: URL.temporaryDirectory.appending(path: "art-\(UUID().uuidString)")
        )
        try Data("a".utf8).write(to: artwork.url(of: "p-keep.jpg"))
        try Data("b".utf8).write(to: artwork.url(of: "p-old.jpg"))
        artwork.prune(keeping: ["p-keep.jpg"])
        #expect(artwork.exists("p-keep.jpg"))
        #expect(!artwork.exists("p-old.jpg"))
    }
}
