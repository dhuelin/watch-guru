import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// What Up Next says about a series besides its episode (#482).
struct UpNextFactsTests {

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/New_York")!
        return calendar
    }

    private var now: Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: 30, hour: 22))!
    }

    /// An air date as the server sends it: the day at UTC midnight.
    private func december(_ day: Int) -> Date {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        return utc.date(from: DateComponents(year: 2026, month: 12, day: day))!
    }

    private func card(watched: Int = 3, aired: Int = 10, airDate: Date? = nil) -> UpNextResponse {
        UpNextResponse(
            airedEpisodes: aired,
            nextEpisodeAirDate: airDate,
            nextEpisodeCode: "S01E04",
            nextEpisodeId: 4,
            primaryTitle: "Severance",
            titleId: 1,
            watchedEpisodes: watched
        )
    }

    @Test("counts what is left, without the one just marked")
    func left() {
        #expect(card().left(with: false) == 7)
        #expect(card().left(with: true) == 6)
        #expect(card(watched: 9).left(with: true) == 0)
        #expect(card(watched: 0, aired: 0).left(with: false) == 0)
    }

    @Test("an episode is new for a week, by the calendar here")
    func new() {
        #expect(card(airDate: december(30)).isNew(now: now, calendar: calendar))
        #expect(card(airDate: december(24)).isNew(now: now, calendar: calendar))
        #expect(!card(airDate: december(23)).isNew(now: now, calendar: calendar))
        // A server from before the date was sent.
        #expect(!card(airDate: nil).isNew(now: now, calendar: calendar))
    }
}
