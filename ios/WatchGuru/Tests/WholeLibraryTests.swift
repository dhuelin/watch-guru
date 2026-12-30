import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The library is read to its last page, not only its first (#400).
struct PagedRowsTests {

    /// Which pages a read asked for, in order.
    private final class Asked: @unchecked Sendable {
        var pages: [Int] = []
    }

    /// Reads `pages` as the server would hand them out, two rows to a page.
    private func read(
        _ pages: [[Int64]],
        maxPages: Int = 10,
        failingAt failing: Int? = nil,
        asked: Asked = Asked()
    ) async throws(APIFailure) -> [Int64] {
        try await PagedRows<Int64>.readAll(pageSize: 2, maxPages: maxPages, id: { $0 }) {
            (index: Int) async throws(APIFailure) -> [Int64] in
            asked.pages.append(index)
            if index == failing { throw APIFailure.offline }
            return index < pages.count ? pages[index] : []
        }
    }

    @Test func aFullPageAsksForTheNext() async throws {
        let asked = Asked()

        let rows = try await read([[1, 2], [3], [9]], asked: asked)

        #expect(rows == [1, 2, 3])
        #expect(asked.pages == [0, 1])
    }

    @Test func anEmptyPageEndsIt() async throws {
        // A library of exactly two full pages: the third comes back empty.
        let asked = Asked()

        let rows = try await read([[1, 2], [3, 4]], asked: asked)

        #expect(rows == [1, 2, 3, 4])
        #expect(asked.pages == [0, 1, 2])
    }

    @Test func aRowOnTwoPagesIsKeptOnce() async throws {
        // A title added between two requests moves every row down by one,
        // so the second page starts with the row the first ended on.
        let rows = try await read([[1, 2], [2, 3], []])

        #expect(rows == [1, 2, 3])
    }

    @Test func aPageThatFailsFailsTheRead() async {
        // Never the first page alone, handed back as the whole library.
        var failure: APIFailure?
        do {
            _ = try await read([[1, 2], [3, 4]], failingAt: 1)
        } catch {
            failure = error
        }

        #expect(failure == .offline)
    }

    @Test func itStopsAtTheLastPageAllowed() async throws {
        let asked = Asked()

        let rows = try await read([[1, 2], [3, 4], [5, 6]], maxPages: 2, asked: asked)

        #expect(rows == [1, 2, 3, 4])
        #expect(asked.pages == [0, 1])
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
        #expect(!series(.watching, watched: 3, aired: 10, next: (1, 4)).hasNewEpisode)
    }

    @Test func aWatchedSeriesKeepsItsCheck() {
        #expect(series(.completed, watched: 10, aired: 10).openProgress == nil)
        #expect(!series(.completed, watched: 10, aired: 10).hasNewEpisode)
    }

    @Test func aWatchedSeriesWithANewEpisodeShowsIt() {
        let returned = series(.completed, watched: 10, aired: 11, next: (2, 1))

        #expect(returned.openProgress?.airedEpisodes == 11)
        #expect(returned.openProgress?.hasNext == true)
        #expect(returned.hasNewEpisode)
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
