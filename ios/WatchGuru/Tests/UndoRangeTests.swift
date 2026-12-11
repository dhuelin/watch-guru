import Testing
import WatchGuruAPI
@testable import WatchGuru

/// What an undo of "mark all up to here" unticks (#224).
///
/// It has to be exactly what the server ticked: the aired, unwatched episodes
/// of the main run up to the target. Anything watched before stays watched.
struct UndoRangeTests {

    private func episode(_ season: Int, _ number: Int, watched: Bool = false, aired: Bool = true) -> EpisodeResponse {
        EpisodeResponse(
            aired: aired,
            code: "S\(season)E\(number)",
            episodeNumber: number,
            id: Int64(season * 100 + number),
            seasonNumber: season,
            watchCount: watched ? 1 : 0,
            watched: watched
        )
    }

    private func season(_ number: Int, _ episodes: [EpisodeResponse]) -> SeasonResponse {
        SeasonResponse(
            airedEpisodes: episodes.filter(\.aired).count,
            episodes: episodes,
            id: Int64(number),
            seasonNumber: number,
            watchedEpisodes: episodes.filter(\.watched).count
        )
    }

    private var seasons: [SeasonResponse] {
        [
            season(0, [episode(0, 1)]),
            season(1, [episode(1, 1, watched: true), episode(1, 2), episode(1, 3)]),
            season(2, [episode(2, 1), episode(2, 2), episode(2, 3, aired: false)]),
        ]
    }

    @Test func leavesOutSpecialsAndWhatWasWatched() {
        let ids = TitleDetailModel.unwatchedUpTo(episode(2, 1), in: seasons)
        #expect(ids == [102, 103, 201])
    }

    @Test func stopsAtTheTargetEpisode() {
        let ids = TitleDetailModel.unwatchedUpTo(episode(1, 2), in: seasons)
        #expect(ids == [102])
    }

    @Test func leavesOutUnairedEpisodes() {
        let ids = TitleDetailModel.unwatchedUpTo(episode(2, 3, aired: false), in: seasons)
        #expect(ids == [102, 103, 201, 202])
    }

    @Test func nothingWhenAllWatched() {
        let watched = [season(1, [episode(1, 1, watched: true)])]
        #expect(TitleDetailModel.unwatchedUpTo(episode(1, 1), in: watched).isEmpty)
    }
}
