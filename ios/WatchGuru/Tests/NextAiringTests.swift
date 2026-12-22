import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Which episode the title screen's countdown is about (#384).
struct NextAiringTests {

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Zurich")!
        return calendar
    }

    /// Noon on 22 Dec 2026 in Zurich.
    private var today: Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: 22, hour: 12))!
    }

    /// An air date as the server sends it: the day at UTC midnight.
    private func airDate(daysFromToday days: Int) -> Date {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        return utc.date(from: DateComponents(year: 2026, month: 12, day: 22 + days))!
    }

    private func episode(_ season: Int, _ number: Int, airsIn days: Int?, aired: Bool = false) -> EpisodeResponse {
        EpisodeResponse(
            airDate: days.map { airDate(daysFromToday: $0) },
            aired: aired,
            code: String(format: "S%02dE%02d", season, number),
            episodeNumber: number,
            id: Int64(season * 100 + number),
            seasonNumber: season,
            watchCount: 0,
            watched: false
        )
    }

    private func season(_ number: Int, _ episodes: EpisodeResponse...) -> SeasonResponse {
        SeasonResponse(
            airedEpisodes: episodes.filter(\.aired).count,
            episodes: episodes,
            id: Int64(number),
            seasonNumber: number,
            watchedEpisodes: 0
        )
    }

    @Test func theEarliestEpisodeStillToAir() {
        let seasons = [season(1, episode(1, 1, airsIn: -7, aired: true), episode(1, 2, airsIn: 3), episode(1, 3, airsIn: 8))]
        let next = NextAiring.find(in: seasons, today: today, calendar: calendar)
        #expect(next?.daysAway == 3)
        #expect(next?.isPremiere == false)
        #expect(next?.seasonNumber == 1)
    }

    @Test func aSeasonsFirstEpisodeIsAPremiere() {
        let seasons = [
            season(1, episode(1, 1, airsIn: -5, aired: true)),
            season(2, episode(2, 1, airsIn: 1), episode(2, 2, airsIn: 8)),
        ]
        let next = NextAiring.find(in: seasons, today: today, calendar: calendar)
        #expect(next?.isPremiere == true)
        #expect(next?.seasonNumber == 2)
        #expect(next?.daysAway == 1)
    }

    @Test func specialsUndatedAndPastEpisodesAreLeftOut() {
        let seasons = [
            season(0, episode(0, 5, airsIn: 1)),
            season(1, episode(1, 1, airsIn: nil), episode(1, 2, airsIn: -1)),
        ]
        #expect(NextAiring.find(in: seasons, today: today, calendar: calendar) == nil)
    }

    /// The server's day turns at UTC midnight, before or after the person's.
    @Test func todaysEpisodeCountsAllDayWhateverTheServersAiredSays() {
        #expect(NextAiring.find(in: [season(1, episode(1, 4, airsIn: 0, aired: true))], today: today, calendar: calendar)?.daysAway == 0)
        #expect(NextAiring.find(in: [season(1, episode(1, 5, airsIn: 1, aired: true))], today: today, calendar: calendar)?.daysAway == 1)
        #expect(NextAiring.find(in: [season(1, episode(1, 3, airsIn: -1))], today: today, calendar: calendar) == nil)
    }
}
