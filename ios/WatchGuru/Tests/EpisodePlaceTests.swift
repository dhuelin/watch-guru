import Testing
@testable import WatchGuru

/// One short form for an episode's place everywhere (#347).
struct EpisodePlaceTests {

    @Test func readsTheServersCode() {
        #expect(EpisodePlace(code: "S02E05") == EpisodePlace(season: 2, episode: 5))
        #expect(EpisodePlace(code: "S00E01") == EpisodePlace(season: 0, episode: 1))
        #expect(EpisodePlace(code: "S2E4") == EpisodePlace(season: 2, episode: 4))
        #expect(EpisodePlace(code: "S10E112") == EpisodePlace(season: 10, episode: 112))
    }

    @Test func leavesAnyOtherShapeAlone() {
        for code in ["", "S", "SE", "S02", "E05", "S02E", "SxE05", "2x05", "S-1E05", "S+2E5", "S02E05 "] {
            #expect(EpisodePlace(code: code) == nil, "\(code)")
        }
        #expect(EpisodePlace.short("2x05") == "2x05")
    }

    @Test func shortAndSpoken() {
        #expect(EpisodePlace.short("S02E05") == "S2\u{00A0}E5")
        #expect(EpisodePlace.spoken("S02E05") == "season 2, episode 5")
    }

    @Test func ranges() {
        let first = EpisodePlace(season: 2, episode: 9)
        #expect(first.range(to: EpisodePlace(season: 2, episode: 12)) == "S2\u{00A0}E9–E12")
        #expect(first.range(to: EpisodePlace(season: 3, episode: 2)) == "S2\u{00A0}E9–S3\u{00A0}E2")
    }
}
