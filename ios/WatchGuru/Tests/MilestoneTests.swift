import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// What the sheet after a mark says an episode completed (#482). The same
/// cases as on Android.
struct MilestoneTests {

    private struct Episode {
        /// Days from today, or nil without a date.
        let airsIn: Int?
        var watched = false
    }

    private let seen = Episode(airsIn: -9, watched: true)
    private let unseen = Episode(airsIn: -9)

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

    private func aired(_ episode: Episode) -> Bool {
        episode.airsIn.map { $0 <= 0 } ?? false
    }

    /// A season, its episodes numbered from 1.
    private func season(_ number: Int, _ episodes: Episode...) -> SeasonResponse {
        SeasonResponse(
            airedEpisodes: episodes.filter(aired).count,
            episodes: episodes.enumerated().map { index, episode in
                EpisodeResponse(
                    airDate: episode.airsIn.map { airDate(daysFromToday: $0) },
                    aired: aired(episode),
                    code: String(format: "S%02dE%02d", number, index + 1),
                    episodeNumber: index + 1,
                    id: Int64(number * 100 + index + 1),
                    seasonNumber: number,
                    watchCount: episode.watched ? 1 : 0,
                    watched: episode.watched
                )
            },
            id: Int64(number),
            seasonNumber: number,
            watchedEpisodes: episodes.filter(\.watched).count
        )
    }

    private func after(_ episodeId: Int64, _ status: String?, _ seasons: SeasonResponse...) -> Milestone? {
        Milestone.after(episodeId, in: seasons, productionStatus: status, today: today, calendar: calendar)
    }

    @Test func aSeasonWithTheNextOneToStart() {
        let milestone = after(
            102, "Returning Series",
            season(1, seen, seen), season(2, Episode(airsIn: 12), Episode(airsIn: 19)))
        #expect(milestone?.kind == .season(1))
        #expect(milestone?.next?.seasonNumber == 2)
        #expect(milestone?.next?.isPremiere == true)
        #expect(milestone?.next?.daysAway == 12)
    }

    @Test func aSeasonWithTheNextOneOutAlready() {
        let milestone = after(
            102, "Returning Series", season(1, seen, seen), season(2, unseen, Episode(airsIn: 5)))
        #expect(milestone == Milestone(kind: .season(1)))
    }

    @Test(arguments: [
        ("Ended", Milestone.Kind.series), ("Canceled", .series),
        // One that goes on may only have finished its season.
        ("Returning Series", .season(2)), (nil, .season(2)),
    ] as [(String?, Milestone.Kind)])
    func theLastEpisodeThereIs(status: String?, kind: Milestone.Kind) {
        // Whatever is left of the specials.
        let milestone = after(201, status, season(0, unseen), season(1, seen, seen), season(2, seen))
        #expect(milestone == Milestone(kind: kind))
    }

    @Test func anEndedSeriesWithAGapIsOnlyASeason() {
        #expect(after(201, "Ended", season(1, seen, unseen), season(2, seen)) == Milestone(kind: .season(2)))
    }

    @Test func caughtUpWhileTheSeasonIsRunning() {
        let milestone = after(
            102, "Returning Series",
            season(1, seen, Episode(airsIn: 0, watched: true), Episode(airsIn: 7)))
        #expect(milestone?.kind == .caughtUp)
        // The next one, not today's, which is watched.
        #expect(milestone?.next?.daysAway == 7)
    }

    @Test func anEpisodeWithoutADateKeepsItsSeasonOpen() {
        #expect(after(101, "Ended", season(1, seen, Episode(airsIn: nil))) == Milestone(kind: .caughtUp))
    }

    @Test func nothingWasCompleted() {
        // In the middle of a season, for a special, and once the mark is gone.
        #expect(after(101, "Returning Series", season(1, seen, unseen)) == nil)
        #expect(after(1, "Ended", season(0, seen), season(1, seen)) == nil)
        #expect(after(102, "Ended", season(1, seen, unseen)) == nil)
    }
}
