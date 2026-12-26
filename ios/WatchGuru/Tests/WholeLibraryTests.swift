import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The library is read to its last page, not only its first (#400).
struct PagedRowsTests {

    /// Reads the pages in turn, as the client does, and says how many were
    /// asked for.
    private func read(_ pages: [[Int64]], pageSize: Int = 2) -> (rows: [Int64], asked: Int) {
        var read = PagedRows<Int64>(pageSize: pageSize)
        var asked = 0
        for page in pages {
            asked += 1
            let more = read.add(page, id: { $0 })
            if !more { break }
        }
        return (read.rows, asked)
    }

    @Test func aFullPageAsksForTheNext() {
        let result = read([[1, 2], [3], [9]])

        #expect(result.rows == [1, 2, 3])
        #expect(result.asked == 2)
    }

    @Test func anEmptyPageEndsIt() {
        // A library of exactly two full pages: the third comes back empty.
        let result = read([[1, 2], [3, 4], [], [9]])

        #expect(result.rows == [1, 2, 3, 4])
        #expect(result.asked == 3)
    }

    @Test func aRowOnTwoPagesIsKeptOnce() {
        // A title added between two requests moves every row down by one,
        // so the second page starts with the row the first ended on.
        let result = read([[1, 2], [2, 3], []])

        #expect(result.rows == [1, 2, 3])
    }
}

/// A Watched series shows its progress again once an episode aired since
/// (#401); otherwise it keeps its check.
struct LibraryOpenProgressTests {

    private func series(
        _ status: WatchlistItemResponse.Status,
        watched: Int,
        aired: Int,
        next: (season: Int, episode: Int)? = nil
    ) -> WatchlistItemResponse {
        WatchlistItemResponse(
            addedAt: .now,
            favorite: false,
            id: 1,
            priority: 0,
            progress: SeriesProgress(
                airedEpisodes: aired,
                nextEpisodeNumber: next?.episode,
                nextSeasonNumber: next?.season,
                percentComplete: aired == 0 ? 0 : watched * 100 / aired,
                watchedEpisodes: watched
            ),
            status: status,
            title: TitleResponse(
                availability: [],
                genres: [],
                id: 1,
                primaryTitle: "Severance",
                providerId: 1,
                titleType: .tvSeries
            )
        )
    }

    @Test func aSeriesUnderWayShowsItsProgress() {
        #expect(series(.watching, watched: 3, aired: 10, next: (1, 4)).openProgress?.watchedEpisodes == 3)
    }

    @Test func aWatchedSeriesKeepsItsCheck() {
        #expect(series(.completed, watched: 10, aired: 10).openProgress == nil)
    }

    @Test func aWatchedSeriesWithANewEpisodeShowsIt() {
        let returned = series(.completed, watched: 10, aired: 11, next: (2, 1))

        #expect(returned.openProgress?.airedEpisodes == 11)
        #expect(returned.openProgress?.hasNext == true)
    }

    @Test func nothingAiredShowsNoProgress() {
        #expect(series(.watchlist, watched: 0, aired: 0).openProgress == nil)
    }
}

/// The title screen re-reads its library entry after a mark that can have
/// changed it (#407), and not while ticking through a series being watched.
struct TitleEntryReloadTests {

    private func progress(watched: Int, next: Int64?) -> TitleProgress {
        TitleProgress(
            airedEpisodes: 10,
            nextEpisodeId: next,
            percentComplete: watched * 10,
            primaryTitle: "Severance",
            remainingMinutes: 0,
            titleId: 1,
            watchedEpisodes: watched
        )
    }

    @Test func aFirstMarkOfASeriesNotInTheLibraryReloads() {
        #expect(TitleDetailModel.entryMayHaveMoved(status: nil, progress: progress(watched: 1, next: 2)))
    }

    @Test func tickingThroughASeriesBeingWatchedDoesNot() {
        #expect(!TitleDetailModel.entryMayHaveMoved(status: .watching, progress: progress(watched: 4, next: 5)))
    }

    @Test func theLastEpisodeReloads() {
        #expect(TitleDetailModel.entryMayHaveMoved(status: .watching, progress: progress(watched: 10, next: nil)))
    }

    @Test func untickingTheOnlyEpisodeReloads() {
        #expect(TitleDetailModel.entryMayHaveMoved(status: .watching, progress: progress(watched: 0, next: 1)))
    }

    @Test func aMarkOnTheWatchlistReloads() {
        #expect(TitleDetailModel.entryMayHaveMoved(status: .watchlist, progress: progress(watched: 1, next: 2)))
    }
}
