import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The season chips on the title screen: their order, and which carry a tick.
struct SeasonChipsTests {

    private func season(_ number: Int, aired: Int = 3, watched: Int = 0) -> SeasonResponse {
        SeasonResponse(
            airedEpisodes: aired,
            episodes: [],
            id: Int64(number),
            seasonNumber: number,
            watchedEpisodes: watched
        )
    }

    @Test func specialsComeAfterTheMainRun() {
        let ordered = SeasonEpisodes.ordered([season(0), season(1), season(2)])
        #expect(ordered.map(\.seasonNumber) == [1, 2, 0])
    }

    @Test func finishedOnceEveryAiredEpisodeIsWatched() {
        #expect(SeasonEpisodes.isFinished(season(1, aired: 3, watched: 3)))
        #expect(!SeasonEpisodes.isFinished(season(1, aired: 3, watched: 2)))
    }

    @Test func nothingAiredIsNotFinished() {
        #expect(!SeasonEpisodes.isFinished(season(3, aired: 0, watched: 0)))
    }
}
