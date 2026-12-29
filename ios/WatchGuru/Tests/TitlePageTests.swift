import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// What the title screen shows for a change before the server has said
/// anything (#413, #414). The same cases as Android's TitlePageTest.
struct TitlePageTests {

    private func page(watched: Set<Int64> = [], status: LibraryEntry.Status? = nil) -> TitlePage {
        SeriesOnServer.page(watched: watched, status: status)
    }

    private func season(_ number: Int, of page: TitlePage) -> SeasonResponse? {
        page.seasons?.seasons.first { $0.seasonNumber == number }
    }

    // MARK: One episode

    @Test("a tick shows on the row, in the season's count and in the progress")
    func tick() {
        let after = page(watched: [101]).with([.episode(id: 102, watched: true)])

        #expect(after.seasons.ticked == [101, 102])
        #expect(season(1, of: after)?.watchedEpisodes == 2)
        #expect(after.progress?.watchedEpisodes == 2)
        #expect(after.progress?.percentComplete == 40)
        #expect(after.progress?.nextEpisodeId == 103)
        #expect(after.progress?.nextEpisodeCode == "S01E03")
    }

    @Test("the same tick twice counts once")
    func tickTwice() {
        let once = page(watched: [101]).with([.episode(id: 102, watched: true)])
        #expect(once.with([.episode(id: 102, watched: true)]) == once)
    }

    @Test("after a skipped episode the next one is the one after the tick, not the gap")
    func nextAfterASkip() {
        // The server's rule: whoever watched S02E01 means to go on from there.
        let after = page(watched: [101]).with([.episode(id: 201, watched: true)])
        #expect(after.progress?.nextEpisodeId == 202)
    }

    @Test("after the last episode there is nothing next, whatever gaps are left")
    func nothingAfterTheLast() {
        let after = page(watched: [101]).with([.episode(id: 202, watched: true)])
        #expect(after.progress?.nextEpisodeId == nil)
        #expect(after.progress?.nextEpisodeCode == nil)
    }

    @Test("with only watched ones after it, the first gap is next")
    func backToTheGap() {
        let after = page(watched: [101, 201, 202]).with([.episode(id: 103, watched: true)])
        #expect(after.progress?.nextEpisodeId == 102)
    }

    @Test("a special counts in its own season only")
    func special() {
        let after = page(watched: [101]).with([.episode(id: 1, watched: true)])
        #expect(season(0, of: after)?.watchedEpisodes == 1)
        #expect(after.progress?.watchedEpisodes == 1)
        #expect(after.progress?.nextEpisodeId == 102)
    }

    @Test("an episode that has not aired is not ticked")
    func unaired() {
        #expect(page().with([.episode(id: 203, watched: true)]) == page())
    }

    @Test("unticking the last one ticked makes it the next again")
    func untickTheLast() {
        let before = page(watched: [101])
        #expect(before.with([.episode(id: 102, watched: true), .episode(id: 102, watched: false)]) == before)
    }

    @Test("unticking an earlier one leaves the next where it is")
    func untickAnEarlierOne() {
        let after = page(watched: [101, 102]).with([.episode(id: 101, watched: false)])
        #expect(after.seasons.ticked == [102])
        #expect(after.progress?.watchedEpisodes == 1)
        #expect(after.progress?.nextEpisodeId == 103)
    }

    @Test("unticking the finale of a finished series offers it again")
    func untickTheFinale() {
        let after = page(watched: [101, 102, 103, 201, 202]).with([.episode(id: 202, watched: false)])
        #expect(after.progress?.nextEpisodeId == 202)
        #expect(after.progress?.percentComplete == 80)
    }

    // MARK: Many at once

    @Test("up to here ticks the main run before it, and no special")
    func upTo() {
        let after = page().with([.upTo(episodeId: 201)])
        #expect(after.seasons.ticked == [101, 102, 103, 201])
        #expect(after.progress?.nextEpisodeId == 202)
    }

    @Test("up to a special ticks nothing, as on the server")
    func upToASpecial() {
        #expect(page().with([.upTo(episodeId: 1)]) == page())
    }

    @Test("a tick far ahead taken back offers the one after the last still ticked")
    func farAheadTakenBack() {
        let after = page(watched: [101])
            .with([.episode(id: 201, watched: true), .episode(id: 201, watched: false)])
        #expect(after.progress?.nextEpisodeId == 102)
    }

    @Test("a season ticks what has aired of it")
    func wholeSeason() {
        let after = page().with([.season(2)])
        #expect(after.seasons.ticked == [201, 202])
        #expect(season(2, of: after)?.watchedEpisodes == 2)
    }

    // MARK: The library entry

    @Test("a status and a rating change the entry")
    func statusAndRating() {
        let after = page(status: .watching).with([.status(.onHold), .rating(8)])
        #expect(after.title.library?.status == .onHold)
        #expect(after.title.library?.rating == 8)
        #expect(after.with([.rating(nil)]).title.library?.rating == nil)
    }

    @Test("Watched on a series ticks its episodes")
    func watchedTicksEpisodes() {
        let after = page(status: .watching).with([.status(.completed)])
        #expect(after.seasons.ticked == [101, 102, 103, 201, 202])
        #expect(after.progress?.nextEpisodeId == nil)
    }

    @Test("removed and added again, it is on its way without an entry")
    func removedAndAdded() {
        let removed = page(status: .watching).with([.removed])
        #expect(removed.title.library == nil)
        #expect(!removed.added)
        let added = removed.with([.added])
        #expect(added.added)
        #expect(added.title.library == nil)
        #expect(!added.with([.removed]).added)
    }

    @Test("an add changes nothing once the server has the entry")
    func addedAlready() {
        #expect(page(status: .watchlist).with([.added]) == page(status: .watchlist))
    }

    // MARK: What waits in the queue

    @Test("only the changes of this title are taken from the queue, in their order")
    func fromTheQueue() {
        let title = SeriesOnServer.titleId
        let item = SeriesOnServer.itemId
        let waiting: [PendingMutation] = [
            .markEpisodeWatched(id: 1, episodeId: 102, titleId: title, watchedAt: .now, clientRef: nil),
            .markEpisodeWatched(id: 2, episodeId: 900, titleId: 8, watchedAt: .now, clientRef: nil),
            .markSeasonWatched(id: 3, titleId: 8, seasonNumber: 1),
            .markWatchedUpTo(id: 4, episodeId: 201, titleId: title),
            .updateLibraryItem(id: 5, itemId: item, status: "ON_HOLD", rating: 7, clearRating: nil),
            .updateLibraryItem(id: 6, itemId: 99, status: "DROPPED", rating: nil, clearRating: nil),
            .removeFromLibrary(id: 7, itemId: 99),
            .addToLibrary(id: 8, providerId: SeriesOnServer.providerId, titleType: "MOVIE", status: nil, forceStatus: nil),
            .logFilmWatched(id: 9, titleId: 8, watchedAt: .now, clientRef: "r"),
        ]
        #expect(page(status: .watching).changes(in: waiting) == [
            .episode(id: 102, watched: true), .upTo(episodeId: 201), .status(.onHold), .rating(7),
        ])
    }

    @Test("a removal and an add that wait are both seen")
    func removalAndAdd() {
        let waiting: [PendingMutation] = [
            .removeFromLibrary(id: 1, itemId: SeriesOnServer.itemId),
            .addToLibrary(
                id: 2, providerId: SeriesOnServer.providerId, titleType: "TV_SERIES", status: nil, forceStatus: nil),
        ]
        #expect(page(status: .watching).changes(in: waiting) == [.removed, .added])
    }

    @Test("a page without its episodes takes a tick quietly")
    func withoutEpisodes() {
        let bare = TitlePage(title: SeriesOnServer.title(nil))
        #expect(bare.with([.episode(id: 101, watched: true)]) == bare)
    }
}
