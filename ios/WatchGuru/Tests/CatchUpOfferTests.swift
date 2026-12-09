import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Which episodes the "also mark the ones before" offer counts.
///
/// It has to agree with what "mark all up to here" fills on the server, or
/// the number it promises is not the number it marks.
struct CatchUpOfferTests {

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
            season(0, [episode(0, 1), episode(0, 2)]),
            season(1, [episode(1, 1, watched: true), episode(1, 2), episode(1, 3)]),
            season(2, [episode(2, 1), episode(2, 2), episode(2, 3), episode(2, 4, aired: false)]),
        ]
    }

    @Test("counts unwatched episodes in earlier seasons and earlier in this one")
    func countsAcrossSeasons() {
        #expect(TitleDetailModel.earlierUnwatched(before: episode(2, 3), in: seasons) == 4)
    }

    @Test("nothing before the first unwatched episode")
    func nothingBefore() {
        #expect(TitleDetailModel.earlierUnwatched(before: episode(1, 2), in: seasons) == 0)
    }

    @Test("specials are never counted, nor offered for")
    func skipsSpecials() {
        #expect(TitleDetailModel.earlierUnwatched(before: episode(2, 1), in: seasons) == 2)
        #expect(TitleDetailModel.earlierUnwatched(before: episode(0, 2), in: seasons) == 0)
    }

    @Test("episodes that have not aired are not counted")
    func skipsUnaired() {
        let gap = [season(1, [episode(1, 1, aired: false), episode(1, 2)])]
        #expect(TitleDetailModel.earlierUnwatched(before: episode(1, 2), in: gap) == 0)
    }
}
