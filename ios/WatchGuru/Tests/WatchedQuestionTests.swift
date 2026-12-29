import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// When "Watched" asks first, and what it says it will do (#415).
struct WatchedQuestionTests {

    private func item(
        _ name: String, watched: Int, of aired: Int, status: WatchlistItemResponse.Status = .watching
    ) -> WatchlistItemResponse {
        item(name, type: .tvSeries, status: status, progress: SeriesProgress(
            airedEpisodes: aired, percentComplete: 0, watchedEpisodes: watched))
    }

    private func film(_ name: String) -> WatchlistItemResponse {
        item(name, type: .movie, status: .watchlist, progress: nil)
    }

    private func item(
        _ name: String, type: TitleResponse.TitleType, status: WatchlistItemResponse.Status, progress: SeriesProgress?
    ) -> WatchlistItemResponse {
        WatchlistItemResponse(
            addedAt: Date(timeIntervalSince1970: 1_800_000_000), favorite: false, id: 1, priority: 0,
            progress: progress, status: status,
            title: TitleResponse(
                availability: [], genres: [], id: 1, primaryTitle: name, providerId: 1, titleType: type))
    }

    @Test("one series is asked about by name, with what it would tick")
    func oneSeries() {
        #expect(WatchedQuestion.about([item("Severance", watched: 7, of: 19)])
            == WatchedQuestion(titles: 1, name: "Severance", episodes: 12))
    }

    @Test("films, a finished series and the last episode of one need no question")
    func nothingToAsk() {
        #expect(WatchedQuestion.about([film("Heat"), film("Alien")]) == nil)
        #expect(WatchedQuestion.about([item("Dark", watched: 26, of: 26)]) == nil)
        #expect(WatchedQuestion.about([item("Dark", watched: 25, of: 26)]) == nil)
        #expect(WatchedQuestion.about([]) == nil)
    }

    @Test("several are counted together, without those already Watched")
    func several() {
        let question = WatchedQuestion.about([
            item("Severance", watched: 7, of: 19),
            item("Dark", watched: 23, of: 26),
            film("Heat"),
            // Watched, with a new season out: the status does not change.
            item("Silo", watched: 10, of: 20, status: .completed),
        ])
        #expect(question == WatchedQuestion(titles: 3, name: nil, episodes: 15))
    }

    private func hit(_ name: String, _ type: SearchHit.TitleType, _ status: LibraryEntry.Status?) -> SearchHit {
        SearchHit(
            library: status.map { LibraryEntry(itemId: 1, status: $0) }, providerId: 1, title: name, titleType: type)
    }

    private func ask(_ hits: SearchHit...) -> WatchedQuestion? {
        WatchedQuestion.about(hits) { $0.library?.status.rawValue }
    }

    @Test("in Search a series under way is asked about, one never started is not")
    func search() {
        #expect(ask(hit("Severance", .tvSeries, .watching))
            == WatchedQuestion(titles: 1, name: "Severance", episodes: nil))
        #expect(ask(hit("Severance", .tvSeries, nil)) == nil)
        #expect(ask(hit("Severance", .tvSeries, .watchlist)) == nil)
        #expect(ask(hit("Severance", .tvSeries, .completed)) == nil)
        #expect(ask(hit("Heat", .movie, .dropped)) == nil)
        #expect(ask(hit("Severance", .tvSeries, .onHold), hit("Heat", .movie, nil))
            == WatchedQuestion(titles: 2, name: nil, episodes: nil))
    }
}
