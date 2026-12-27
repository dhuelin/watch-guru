import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Changes seen from the screens' side, against a server that answers (#412).
///
/// ``OfflineClientTests`` shows what happens without a connection. These
/// show the rest: what goes out, in which order, and what the app makes of
/// each answer, with the generated client and its mapping of failures in
/// between as they are in the app.
struct OfflineClientServerTests {

    private let server = StubServer()
    private let store = InMemoryOfflineStore()
    private let queue: MutationQueue
    private let cache: SnapshotCache
    private let offline: OfflineClient

    init() {
        queue = MutationQueue(store: store)
        cache = SnapshotCache(store: store)
        offline = Self.client(server: server, cache: cache, queue: queue)
    }

    private static func client(
        server: StubServer, cache: SnapshotCache, queue: MutationQueue,
        patience: Duration = OfflineClient.patience
    ) -> OfflineClient {
        // A folder of this test's own: the widget feed is a file, and the
        // tests run side by side.
        let folder = FileManager.default.temporaryDirectory
            .appending(path: "offline-server-tests-\(UUID().uuidString)")
        return OfflineClient(
            client: WatchGuruClient(
                baseURL: server.baseURL,
                tokens: InMemoryTokenStore(tokens: Tokens(
                    accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
                requests: StubRequests()
            ),
            cache: cache,
            queue: queue,
            feed: WidgetFeedStore(directory: folder),
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art")),
            patience: patience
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

    private typealias Path = StubServer.Path

    // MARK: Order

    @Test("with nothing waiting a change goes straight to the server")
    func sentAtOnce() async {
        #expect(await offline.unmarkEpisode(episodeId: 1) == .sent)

        #expect(server.changes == [Path.unmark(1)])
        #expect(queue.pending().isEmpty)
    }

    @Test("what waits is sent first, and a new change behind it")
    func waitingGoesFirst() async {
        // Sent directly, the new change overtook the one from the tunnel,
        // and was undone by it when that one was replayed afterwards.
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }

        // Kept at once, before anything is asked of the network.
        #expect(await offline.unmarkEpisode(episodeId: 2) == .queued)
        await offline.sync()

        #expect(server.changes == [Path.unmark(1), Path.unmark(2)])
        #expect(queue.pending().isEmpty)
    }

    @Test("a change made while the server fails on an older one waits behind it")
    func behindAFailure() async {
        server.answers { $0.line == Path.unmark(1) ? .status(500) : .done }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }

        #expect(await offline.unmarkEpisode(episodeId: 2) == .queued)
        let outcome = await offline.sync()

        #expect(outcome.stoppedTransient)
        #expect(outcome.sent == 0)
        // Never the second: it is not tried past the first.
        #expect(!server.changes.isEmpty)
        #expect(server.changes.allSatisfy { $0 == Path.unmark(1) })
        #expect(queue.pending().map(\.id) == [1, 2])
    }

    @Test("two changes made at once reach the server one after the other, in the order made")
    func oneAtATime() async throws {
        let offline = self.offline
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .done
        }

        async let first = offline.unmarkEpisode(episodeId: 1)
        await gate.reached(1)
        async let second = offline.unmarkEpisode(episodeId: 2)
        // The second has nothing to wait for but its turn. Time enough to
        // overtake, if it could.
        try await Task.sleep(for: .milliseconds(200))
        #expect(server.changes == [Path.unmark(1)])

        gate.open()

        #expect(await first == .sent)
        #expect(await second == .sent)
        #expect(server.changes == [Path.unmark(1), Path.unmark(2)])
        #expect(server.mostAtOnce == 1)
    }

    @Test("a run through the queue and a change at once do not overtake each other")
    func aRunAndAChange() async {
        let offline = self.offline
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .done
        }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }

        async let run = offline.sync()
        await gate.reached(1)
        // The run is at the server with the first. The new change joins the
        // queue, and the run takes it along.
        #expect(await offline.unmarkEpisode(episodeId: 2) == .queued)
        gate.open()
        _ = await run
        await offline.sync()

        #expect(server.changes == [Path.unmark(1), Path.unmark(2)])
        #expect(server.mostAtOnce == 1)
        #expect(queue.pending().isEmpty)
    }

    // MARK: Answers to a change sent directly

    @Test("without a connection a change waits, and goes out when there is one")
    func offlineThenBack() async {
        server.answers { _ in .unreachable }
        #expect(await offline.unmarkEpisode(episodeId: 1) == .queued)
        #expect(queue.pending().count == 1)

        server.answers { StubServer.usual($0) }
        let outcome = await offline.sync()

        #expect(outcome.sent == 1)
        #expect(queue.pending().isEmpty)
    }

    @Test("a refusal is shown where the change was made, and nothing is kept")
    func aRefusalIsNotQueued() async {
        server.answers { _ in .status(400) }

        let written = await offline.unmarkEpisode(episodeId: 1)

        #expect(written == .failed(.unexpected(status: 400, message: nil)))
        #expect(queue.pending().isEmpty)
    }

    @Test("an answer the app cannot read is still a change the server made")
    func unreadableIsSent() async {
        // Reported as failed, the user saw an error for a mark the server
        // had recorded, and marked it again.
        server.answers { _ in .unreadable }

        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .details) == .sent)
        #expect(queue.pending().isEmpty)
    }

    @Test("a change the server does not answer in time waits instead")
    func noAnswerInTime() async {
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .done
        }
        let impatient = Self.client(server: server, cache: cache, queue: queue, patience: .milliseconds(100))

        #expect(await impatient.unmarkEpisode(episodeId: 1) == .queued)
        #expect(queue.pending().count == 1)

        gate.open()
        #expect(await impatient.sync().sent == 1)
        #expect(queue.pending().isEmpty)
    }

    // MARK: One viewing

    @Test("an episode tapped again a moment after its mark was accepted is the same viewing")
    func tappedAgain() async {
        // A card that was still on screen. Under a reference of its own the
        // server filed it as a rewatch; under the first one it answers with
        // the viewing it has.
        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext) == .sent)
        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext) == .sent)

        let references = server.requests.filter { $0.line == Path.mark }.compactMap(\.clientRef)
        #expect(references.count == 2)
        #expect(references.first == references.last)
    }

    @Test("an episode unmarked in between is a new viewing")
    func tappedAgainAfterAnUnmark() async {
        _ = await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext)
        _ = await offline.unmarkEpisode(episodeId: 5)
        _ = await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext)

        let references = server.requests.filter { $0.line == Path.mark }.compactMap(\.clientRef)
        #expect(references.count == 2)
        #expect(references.first != references.last)
    }

    // MARK: Up Next

    @Test("a list asked for before a mark was accepted does not offer its episode again")
    func aListOnItsWay() async throws {
        let offline = self.offline
        let list = [next(title: 1, episode: 11), next(title: 2, episode: 21)]
        let gate = Gate()
        server.answers { request in
            guard request.line == Path.upNext else { return StubServer.usual(request) }
            await gate.pass()
            return .json(list)
        }

        async let asked = offline.upNext()
        await gate.reached(1)
        // The server made the list before it knew of this.
        #expect(await offline.markEpisodeWatched(episodeId: 11, titleId: 1, source: .details) == .sent)
        gate.open()

        #expect(try await asked.map(\.nextEpisodeId) == [21])
        // And what is kept for a tunnel is the corrected list.
        let kept: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(kept?.value.map(\.nextEpisodeId) == [21])
    }

    @Test("a mark the server accepted corrects the list kept for a tunnel")
    func theKeptListIsCorrected() async {
        cache.put(SnapshotCache.Key.upNext, [next(title: 1, episode: 11), next(title: 2, episode: 21)])

        _ = await offline.markEpisodeWatched(episodeId: 11, titleId: 1, source: .details)
        _ = await offline.markWatchedUpTo(episodeId: 25, titleId: 2)

        let kept: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(kept?.value.isEmpty == true)
    }

    @Test("a mark sent from the queue corrects it too")
    func theKeptListIsCorrectedByARun() async {
        cache.put(SnapshotCache.Key.upNext, [next(title: 1, episode: 11), next(title: 2, episode: 21)])
        queue.enqueue {
            .markEpisodeWatched(id: $0, episodeId: 11, titleId: 1, watchedAt: .now, clientRef: "a")
        }

        await offline.sync()

        let kept: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(kept?.value.map(\.nextEpisodeId) == [21])
    }

    // MARK: Signing out

    @Test("a change answered after its user signed out is neither kept nor reported as theirs")
    func signedOutBeforeTheAnswer() async {
        let offline = self.offline
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .unreachable
        }

        async let written = offline.unmarkEpisode(episodeId: 1)
        await gate.reached(1)
        await offline.clearLocalData()
        gate.open()

        // Without a connection it would have been queued, for whoever signs
        // in next.
        #expect(await written == .failed(.unauthorised))
        #expect(queue.pending().isEmpty)
    }

    @Test("a change that waited for its turn when its user signed out is not sent")
    func signedOutBeforeTheTurn() async {
        let offline = self.offline
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .done
        }

        async let first = offline.unmarkEpisode(episodeId: 1)
        await gate.reached(1)
        async let second = offline.unmarkEpisode(episodeId: 2)
        // Time for the second to be waiting for its turn.
        try? await Task.sleep(for: .milliseconds(200))
        await offline.clearLocalData()
        gate.open()

        _ = await first
        #expect(await second == .failed(.unauthorised))
        #expect(server.changes == [Path.unmark(1)])
        #expect(queue.pending().isEmpty)
    }

    @Test("a run through the queue sends nothing more once its user has signed out")
    func signedOutDuringARun() async {
        let offline = self.offline
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .done
        }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 2) }

        async let run = offline.sync()
        await gate.reached(1)
        await offline.clearLocalData()
        // What the next user does in the meantime is theirs, and stays.
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 7) }
        gate.open()
        let outcome = await run

        #expect(outcome.sent == 0)
        #expect(server.changes == [Path.unmark(1)])
        #expect(queue.pending() == [.unmarkEpisode(id: 1, episodeId: 7)])
    }

    // MARK: What was given up

    @Test("a change the server refuses from the queue is counted until it has been shown")
    func lostIsCountedAndKept() async {
        server.answers { _ in .status(422) }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }

        let outcome = await offline.sync()

        #expect(outcome.lost == 1)
        #expect(await offline.lostCount() == 1)
        // Beside the queue, for a launch that did not see this run.
        #expect(MutationQueue(store: store).lost() == 1)

        await offline.lostShown()
        #expect(MutationQueue(store: store).lost() == 0)
    }

    @Test("whoever listens is told how a run ended, what waits and what is owed a word")
    func theRunIsReported() async {
        server.answers { $0.line == Path.unmark(1) ? .status(422) : .unreachable }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 2) }
        queue.addLost(2)
        let heard = Heard()
        await offline.setOnSynced { outcome, waiting, lost in heard.note(outcome, waiting, lost) }

        await offline.sync()

        #expect(heard.last?.outcome.lost == 1)
        #expect(heard.last?.waiting == 1)
        // This run's and the two nobody has seen yet.
        #expect(heard.last?.lost == 3)
    }

    /// What the listener was told.
    private final class Heard: @unchecked Sendable {
        private let lock = NSLock()
        private var told: [(outcome: SyncEngine.Outcome, waiting: Int, lost: Int)] = []

        func note(_ outcome: SyncEngine.Outcome, _ waiting: Int, _ lost: Int) {
            lock.withLock { told.append((outcome, waiting, lost)) }
        }

        var last: (outcome: SyncEngine.Outcome, waiting: Int, lost: Int)? {
            lock.withLock { told.last }
        }
    }
}
