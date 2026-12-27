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
    private let offline: OfflineClient

    init() {
        queue = MutationQueue(store: store)
        cache = SnapshotCache(store: store)
        // A folder of this test's own: the widget feed is a file, and the
        // tests run side by side.
        let folder = FileManager.default.temporaryDirectory
            .appending(path: "offline-client-tests-\(UUID().uuidString)")
        offline = OfflineClient(
            client: WatchGuruClient(
                // Nothing listens there, so every call ends as "offline".
                baseURL: URL(string: "https://localhost:1")!,
                tokens: InMemoryTokenStore(tokens: Tokens(
                    accessToken: "access", refreshToken: "refresh", expiresIn: 900))
            ),
            cache: cache,
            queue: queue,
            feed: WidgetFeedStore(directory: folder),
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art"))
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
        #expect(await offline.markWatchedUpTo(episodeId: 3) == .queued)

        #expect(queue.pending().map(\.id) == [1, 2, 3])
        #expect(await offline.pendingCount() == 3)
    }

    @Test("a sync and a change at once both come back")
    func turnsAreHandedOn() async {
        // Each waits for the other's turn to end. A turn that was never
        // handed on would leave this test hanging rather than failing.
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
        let first = queue.waitingMark(episodeId: 5)
        #expect(first?.clientRef != nil)

        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .widget) == .queued)

        #expect(queue.pending().count == 1)
        #expect(queue.waitingMark(episodeId: 5)?.clientRef == first?.clientRef)
        #expect(queue.waitingMark(episodeId: 5)?.watchedAt == first?.watchedAt)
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

    @Test("a waiting catch-up hides its episode from Up Next too")
    func upNextWithoutAWaitingCatchUp() async throws {
        cache.put(SnapshotCache.Key.upNext, [next(title: 1, episode: 11)])

        _ = await offline.markWatchedUpTo(episodeId: 11)

        #expect(try await offline.upNext().isEmpty)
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

        await offline.clearLocalData()

        #expect(queue.pending().isEmpty)
        #expect(await offline.pendingCount() == 0)
    }
}
