import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Changes made without a connection, seen from the screens' side (#412).
///
/// ``OfflineSyncTests`` pins what the engine does with one answer, and
/// ``PendingMutationTests`` what the queue keeps. These go through the client
/// the screens use, against an address nothing answers on, which is what
/// "no connection" is: every change has to wait, in its turn, and what waits
/// is neither offered again nor recorded as a second viewing.
struct OfflineClientTests {

    private let store = InMemoryOfflineStore()
    private let queue: MutationQueue
    private let cache: SnapshotCache
    private let feed: WidgetFeedStore
    private let offline: OfflineClient

    init() {
        queue = MutationQueue(store: store)
        cache = SnapshotCache(store: store)
        // A folder of this test's own: the widget feed is a file, and the
        // tests run side by side.
        let folder = FileManager.default.temporaryDirectory
            .appending(path: "offline-client-tests-\(UUID().uuidString)")
        feed = WidgetFeedStore(directory: folder)
        offline = OfflineClient(
            client: WatchGuruClient(
                // Nothing listens there, so every call ends as "offline".
                baseURL: URL(string: "https://localhost:1")!,
                tokens: InMemoryTokenStore(tokens: Tokens(
                    accessToken: "access", refreshToken: "refresh", expiresIn: 900))
            ),
            cache: cache,
            queue: queue,
            feed: feed,
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art"))
        )
    }

    private func row(title: Int64, episode: Int64) -> WidgetFeed.Episode {
        WidgetFeed.Episode(
            titleId: title, episodeId: episode, title: "Series \(title)",
            episodeCode: "S1E2", episodeName: nil,
            watchedEpisodes: 1, airedEpisodes: 10
        )
    }

    private func next(title: Int64, episode: Int64) -> UpNextResponse {
        UpNextResponse(
            airedEpisodes: 10,
            nextEpisodeCode: "S01E02",
            nextEpisodeId: episode,
            primaryTitle: "Series \(title)",
            titleId: title,
            watchedEpisodes: 1
        )
    }

    @Test("a change made without a connection waits, behind what already waits")
    func changesWaitInOrder() async {
        #expect(await offline.unmarkEpisode(episodeId: 1) == .queued)
        #expect(await offline.unmarkEpisode(episodeId: 2) == .queued)
        #expect(await offline.markWatchedUpTo(episodeId: 3, titleId: 9) == .queued)

        #expect(queue.pending().map(\.id) == [1, 2, 3])
        #expect(await offline.pendingCount() == 3)
    }

    @Test("a sync and a change at once both come back")
    func turnsAreHandedOn() async {
        // Each waits for the other's turn to end. A turn that was never
        // handed on would leave this test hanging rather than failing.
        let offline = self.offline
        async let synced = offline.sync()
        async let first = offline.unmarkEpisode(episodeId: 1)
        async let second = offline.unmarkEpisode(episodeId: 2)

        #expect(await first == .queued)
        #expect(await second == .queued)
        #expect(await synced.sent == 0)
        #expect(queue.pending().count == 2)
    }

    @Test("an episode marked again while its mark waits is one viewing")
    func aSecondMarkIsTheSameViewing() async {
        // The card still offered it, or the widget did. Sent as two marks
        // with two references and two times, the server filed a viewing and
        // a rewatch.
        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext) == .queued)
        let first = queue.pending().first?.episodeMark
        #expect(first?.clientRef != nil)

        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .widget) == .queued)

        #expect(queue.pending().count == 1)
        #expect(queue.pending().first?.episodeMark?.clientRef == first?.clientRef)
        #expect(queue.pending().first?.episodeMark?.watchedAt == first?.watchedAt)
    }

    @Test("an episode unmarked and marked again while offline is a new viewing")
    func markedAgainAfterAnUnmark() async {
        _ = await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext)
        let first = queue.pending().first?.episodeMark?.clientRef

        #expect(await offline.unmark([5]))
        _ = await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext)

        // The unmark first, so that the server is left with one (#567).
        #expect(queue.pending().count == 2)
        #expect(queue.pending().first?.episodeMark == nil)
        #expect(queue.pending().last?.episodeMark != nil)
        #expect(queue.pending().last?.episodeMark?.clientRef != first)
    }

    @Test("Up Next leaves out an episode whose mark waits, and brings it back when the mark is taken back")
    func upNextWithoutWaitingMarks() async throws {
        // The last list the server gave, which is all there is in a tunnel.
        cache.put(SnapshotCache.Key.upNext, [next(title: 1, episode: 11), next(title: 2, episode: 21)])
        #expect(try await offline.upNext().map(\.nextEpisodeId) == [11, 21])

        _ = await offline.markEpisodeWatched(episodeId: 11, titleId: 1, source: .upNext)
        #expect(try await offline.upNext().map(\.nextEpisodeId) == [21])

        // The undo: the unmark replaces the mark in the queue, and the
        // episode is next again.
        #expect(await offline.unmark([11]))
        #expect(try await offline.upNext().map(\.nextEpisodeId) == [11, 21])
    }

    @Test("a waiting catch-up hides its series from Up Next, whatever episode the card offers")
    func upNextWithoutAWaitingCatchUp() async throws {
        // The card offers episode 12; the user marked everything up to 15
        // on the title screen. The card would otherwise go on offering 12,
        // and a tap on it would be filed as a rewatch once the catch-up had
        // been sent.
        cache.put(SnapshotCache.Key.upNext, [next(title: 1, episode: 12), next(title: 2, episode: 21)])

        _ = await offline.markWatchedUpTo(episodeId: 15, titleId: 1)

        #expect(try await offline.upNext().map(\.nextEpisodeId) == [21])
    }

    @Test("a waiting season mark hides its series from Up Next")
    func upNextWithoutAWaitingSeason() async throws {
        cache.put(SnapshotCache.Key.upNext, [next(title: 1, episode: 12), next(title: 2, episode: 21)])

        _ = await offline.markSeasonWatched(titleId: 1, seasonNumber: 1)

        #expect(try await offline.upNext().map(\.nextEpisodeId) == [21])
    }

    @Test("a catch-up or a season mark takes its series off the widget, waiting or sent")
    func theWidgetAfterARangeMark() async {
        // Without a connection nothing gives the widget a new list. The
        // series stayed there with an episode the catch-up covers, and a tap
        // on it was queued behind the catch-up and filed as a rewatch.
        feed.write(WidgetFeed(
            entries: [row(title: 1, episode: 12), row(title: 2, episode: 21), row(title: 3, episode: 31)],
            storedAt: .now))

        _ = await offline.markWatchedUpTo(episodeId: 15, titleId: 1)
        #expect(feed.read()?.entries.map(\.titleId) == [2, 3])

        _ = await offline.markSeasonWatched(titleId: 3, seasonNumber: 1)
        #expect(feed.read()?.entries.map(\.titleId) == [2])
    }

    @Test("a catch-up queued by a build that did not keep the series hides the episode it names")
    func upNextWithoutAnOlderCatchUp() async throws {
        cache.put(SnapshotCache.Key.upNext, [next(title: 1, episode: 11), next(title: 2, episode: 21)])

        queue.enqueue { .markWatchedUpTo(id: $0, episodeId: 11, titleId: nil) }

        #expect(try await offline.upNext().map(\.nextEpisodeId) == [21])
    }

    @Test("a rating made in the tunnel and the status after it wait as one change")
    func ratingThenStatus() async {
        _ = await offline.updateLibraryItem(itemId: 7, UpdateWatchlistItem(rating: 8))
        _ = await offline.updateLibraryItem(itemId: 7, UpdateWatchlistItem(status: .completed))

        #expect(queue.pending() == [
            .updateLibraryItem(id: 2, itemId: 7, status: "COMPLETED", rating: 8, clearRating: nil)
        ])
    }

    @Test("signing out leaves nothing waiting and nothing counted")
    func signOutClears() async {
        _ = await offline.unmarkEpisode(episodeId: 1)
        queue.addLost(2)

        await offline.clearLocalData()

        #expect(queue.pending().isEmpty)
        #expect(await offline.pendingCount() == 0)
        #expect(await offline.lostCount() == 0)
    }

    @Test("what was given up is still owed a word after a relaunch, until it has been shown")
    func lostIsOwedUntilShown() async {
        // Counted by a run nobody saw the end of: the next launch reads it
        // from beside the queue.
        queue.addLost(2)
        #expect(await offline.lostCount() == 2)

        await offline.lostShown()

        #expect(await offline.lostCount() == 0)
        #expect(queue.lost() == 0)
    }
}
