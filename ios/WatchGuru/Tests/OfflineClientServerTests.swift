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
///
/// With a time limit: several of these wait for the server or for a turn,
/// and a turn that is never handed on would otherwise hang the run instead
/// of failing it.
@Suite(.timeLimit(.minutes(1)))
struct OfflineClientServerTests {

    private let server = StubServer()
    private let store = InMemoryOfflineStore()
    private let queue: MutationQueue
    private let cache: SnapshotCache
    private let feed: WidgetFeedStore
    private let offline: OfflineClient

    init() {
        queue = MutationQueue(store: store)
        cache = SnapshotCache(store: store)
        feed = WidgetFeedStore(directory: Self.folder())
        offline = Self.client(server: server, cache: cache, queue: queue, feed: feed)
    }

    /// A folder of one test's own: the widget feed is a file, and the tests
    /// run side by side.
    private static func folder() -> URL {
        FileManager.default.temporaryDirectory.appending(path: "offline-server-tests-\(UUID().uuidString)")
    }

    private static func client(
        server: StubServer, cache: SnapshotCache, queue: MutationQueue,
        feed: WidgetFeedStore? = nil,
        patience: Duration = OfflineClient.patience
    ) -> OfflineClient {
        let folder = Self.folder()
        return OfflineClient(
            client: WatchGuruClient(
                baseURL: server.baseURL,
                tokens: InMemoryTokenStore(tokens: Tokens(
                    accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
                requests: StubRequests()
            ),
            cache: cache,
            queue: queue,
            feed: feed ?? WidgetFeedStore(directory: folder),
            comingUpFeed: ComingUpFeedStore(directory: folder),
            artwork: WidgetArtwork(directory: folder.appending(path: "art")),
            patience: patience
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

    private typealias Path = StubServer.Path

    /// Returns once a change waits for its turn behind another.
    private func waiting(_ offline: OfflineClient) async {
        while await offline.waitingForTurn() == 0 {
            // Past the time limit a sleep fails at once: without the way out
            // this would go round for good, at full speed.
            do { try await Task.sleep(for: .milliseconds(5)) } catch { return }
        }
    }

    // MARK: Undo

    @Test("an undo says that it is one, and an unwatching does not (#479)")
    func undoSaysSo() async {
        _ = await offline.takeBack([1], undo: true)
        _ = await offline.takeBack([2], undo: false)
        #expect(await offline.unmark([3]))

        let asked = server.requests.filter { $0.method == "DELETE" }
        #expect(asked.map(\.line) == [Path.unmark(1), Path.unmark(2), Path.unmark(3)])
        #expect(asked.map { $0.query == "undo=true" } == [true, false, true])
    }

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

    @Test("a list that loads shows a connection, and what waits goes out", arguments: [true, false])
    func sentAfterARead(_ upNext: Bool) async throws {
        server.answers { request in
            request.line == "GET /api/v1/me/watchlist"
                ? StubServer.Answer(status: 200, body: Data("[]".utf8)) : StubServer.usual(request)
        }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }

        if upNext { _ = try await offline.upNext() } else { _ = try await offline.library() }

        while !queue.pending().isEmpty {
            do { try await Task.sleep(for: .milliseconds(5)) } catch { break }
        }
        #expect(server.changes == [Path.unmark(1)])
    }

    @Test("a list that loads is no reason to try again what the server fails on")
    func notAfterAFailure() async throws {
        server.answers { $0.line == Path.unmark(1) ? .status(500) : StubServer.usual($0) }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }
        await offline.sync()
        let tried = server.changes.count

        _ = try await offline.upNext()
        // A run started by the read would have had its turn before this one.
        await offline.sync()
        #expect(server.changes.count == 2 * tried)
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

        let firstWritten = await first
        let secondWritten = await second
        #expect(firstWritten == .sent)
        #expect(secondWritten == .sent)
        #expect(server.changes == [Path.unmark(1), Path.unmark(2)])
        #expect(server.mostAtOnce == 1)
    }

    @Test("a change that waited its turn behind one that could not be sent is not sent past it")
    func notPastOneThatCouldNotBeSent() async {
        // Two changes at once, with nothing waiting. The connection drops
        // under the first and is back for the second: sent then, the second
        // would land before the first, which only goes out with the queue.
        let offline = self.offline
        let gate = Gate()
        let dropped = Once()
        server.answers { _ in
            await gate.pass()
            return dropped.first() ? .unreachable : .done
        }

        async let first = offline.unmarkEpisode(episodeId: 1)
        await gate.reached(1)
        async let second = offline.unmarkEpisode(episodeId: 2)
        await waiting(offline)
        gate.open()

        let firstWritten = await first
        let secondWritten = await second
        #expect(firstWritten == .queued)
        #expect(secondWritten == .queued)
        await offline.sync()
        // The attempt that failed, then both from the queue in the order
        // they were made.
        #expect(server.changes == [Path.unmark(1), Path.unmark(1), Path.unmark(2)])
        #expect(server.mostAtOnce == 1)
        #expect(queue.pending().isEmpty)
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

    @Test("a change the connection failed on in another way waits too")
    func brokenOnTheWay() async {
        // A reply that was no HTTP. The server said nothing about the
        // change, which may or may not have arrived: shown as failed and
        // dropped it was lost, sent again later it lands once.
        server.answers { _ in StubServer.Answer(failure: .cannotParseResponse) }

        #expect(await offline.unmarkEpisode(episodeId: 1) == .queued)
        #expect(queue.pending().count == 1)

        // A run through the queue stops at it, and counts nothing against
        // it.
        let outcome = await offline.sync()
        #expect(outcome.stoppedOffline)
        #expect(queue.attempts(of: 1) == nil)
        #expect(queue.pending().count == 1)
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

    @Test("an episode tapped again while other changes wait is queued as the same viewing")
    func tappedAgainWhileOthersWait() async {
        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext) == .sent)
        server.answers { _ in .unreachable }
        #expect(await offline.unmarkEpisode(episodeId: 1) == .queued)

        // Joins the queue behind the unmark, under the reference the server
        // already has.
        #expect(await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext) == .queued)

        let sent = server.requests.first { $0.line == Path.mark }?.clientRef
        let waiting = queue.pending().compactMap(\.episodeMark).first
        #expect(sent != nil)
        #expect(waiting?.clientRef == sent)
    }

    @Test("the next person's mark of the same episode is a viewing of their own")
    func theNextPersonsMark() async {
        _ = await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext)

        await offline.clearLocalData()
        _ = await offline.markEpisodeWatched(episodeId: 5, titleId: 9, source: .upNext)

        let references = server.requests.filter { $0.line == Path.mark }.compactMap(\.clientRef)
        #expect(references.count == 2)
        #expect(references.first != references.last)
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

    @Test("asks for as many series as the server gives (#512)")
    func asksForAllThereIs() async throws {
        _ = try await offline.upNext()
        let asked = server.requests.filter { $0.line == Path.upNext }
        #expect(asked.map(\.query) == ["limit=50"])
    }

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

        let shown = try await asked
        #expect(shown.map(\.nextEpisodeId) == [21])
        // And what is kept for a tunnel is the corrected list.
        let kept: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(kept?.value.map(\.nextEpisodeId) == [21])
    }

    @Test("a catch-up and a season keep the time they were marked, however late they are sent (#696)")
    func rangesKeepTheirTime() async throws {
        let friday = Date(timeIntervalSince1970: 1_800_000_000)
        queue.enqueue { .markWatchedUpTo(id: $0, episodeId: 15, titleId: 1, watchedAt: friday) }
        queue.enqueue { .markSeasonWatched(id: $0, titleId: 2, seasonNumber: 1, watchedAt: friday) }
        // From an older version of the app, which did not keep the time.
        queue.enqueue { .markSeasonWatched(id: $0, titleId: 3, seasonNumber: 1) }
        await offline.sync()

        // One that goes straight to the server says when, too.
        let before = Date.now
        #expect(await offline.markSeasonWatched(titleId: 5, seasonNumber: 1) == .sent)

        // One that finds no connection is kept with the time of the tap.
        server.answers { _ in .unreachable }
        #expect(await offline.markWatchedUpTo(episodeId: 25, titleId: 4) == .queued)
        guard case .markWatchedUpTo(_, _, _, let kept?) = queue.pending().first else {
            Issue.record("no time was kept")
            return
        }
        #expect(kept >= before.addingTimeInterval(-1) && kept <= .now)

        let sent = server.requests.filter { [Path.upTo, Path.season].contains($0.line) }.prefix(4)
        let decoder = WatchGuruAPIAPIConfiguration.shared.codableHelper.jsonDecoder
        struct Body: Decodable { let watchedAt: Date? }
        let times = try sent.map { try decoder.decode(Body.self, from: $0.body).watchedAt }
        #expect(times.prefix(3) == [friday, friday, nil])
        let direct = try #require(times.last ?? nil)
        #expect(direct >= before.addingTimeInterval(-1) && direct <= .now)
    }

    @Test("a mark the server accepted corrects the list kept for a tunnel")
    func theKeptListIsCorrected() async {
        cache.put(SnapshotCache.Key.upNext, [
            next(title: 1, episode: 11), next(title: 2, episode: 21), next(title: 3, episode: 31),
            next(title: 4, episode: 41)
        ])

        _ = await offline.markEpisodeWatched(episodeId: 11, titleId: 1, source: .details)
        let afterAMark: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(afterAMark?.value.map(\.titleId) == [2, 3, 4])

        // A catch-up and a season: the series, whatever its card offers.
        _ = await offline.markWatchedUpTo(episodeId: 25, titleId: 2)
        let afterACatchUp: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(afterACatchUp?.value.map(\.titleId) == [3, 4])

        _ = await offline.markSeasonWatched(titleId: 3, seasonNumber: 1)
        let afterASeason: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(afterASeason?.value.map(\.titleId) == [4])
    }

    @Test("a list that arrives after sign-out is not kept for the next person")
    func aListAfterSignOut() async throws {
        let offline = self.offline
        let list = [next(title: 1, episode: 11)]
        let gate = Gate()
        server.answers { request in
            guard request.line == Path.upNext else { return StubServer.usual(request) }
            await gate.pass()
            return .json(list)
        }

        async let asked = offline.upNext()
        await gate.reached(1)
        await offline.clearLocalData()
        gate.open()

        // Handed back to the screen that asked, which is going away.
        let handedBack = try await asked
        #expect(handedBack.map(\.nextEpisodeId) == [11])
        // Not what the next person finds without a connection.
        let kept: SnapshotCache.Cached<[UpNextResponse]>? = cache.get(SnapshotCache.Key.upNext)
        #expect(kept == nil)
    }

    @Test("a catch-up or a season the server took is off the widget as well")
    func theWidgetAfterARangeMark() async {
        // The row's episode is one of those just marked. Which comes next
        // the next list says.
        feed.write(WidgetFeed(
            entries: [row(title: 1, episode: 12), row(title: 2, episode: 21), row(title: 3, episode: 31)],
            storedAt: .now))

        #expect(await offline.markWatchedUpTo(episodeId: 15, titleId: 1) == .sent)
        #expect(feed.read()?.entries.map(\.titleId) == [2, 3])

        #expect(await offline.markSeasonWatched(titleId: 3, seasonNumber: 1) == .sent)
        #expect(feed.read()?.entries.map(\.titleId) == [2])
    }

    @Test("a catch-up the server refused leaves the widget as it was")
    func theWidgetAfterARefusal() async {
        server.answers { _ in .status(400) }
        feed.write(WidgetFeed(
            entries: [row(title: 1, episode: 12), row(title: 2, episode: 21)], storedAt: .now))

        let written = await offline.markWatchedUpTo(episodeId: 15, titleId: 1)

        #expect(written == .failed(.unexpected(status: 400, message: nil)))
        #expect(feed.read()?.entries.map(\.titleId) == [1, 2])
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
        let answer = await written
        #expect(answer == .failed(.unauthorised))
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
        await waiting(offline)
        await offline.clearLocalData()
        gate.open()

        _ = await first
        let secondWritten = await second
        #expect(secondWritten == .failed(.unauthorised))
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

    // MARK: Several changes made as one (#415)

    @Test("what is taken back together waits together once the connection goes")
    func takeBackCutOff() async {
        let offline = self.offline
        server.answers { $0.line == Path.unmark(2) ? .unreachable : .done }

        let outcome = await offline.takeBack([3, 2, 1], undo: true, status: (itemId: 7, status: .onHold))

        #expect(outcome == OfflineClient.Together(done: 4, written: .queued))
        // Not the first again, and nothing sent past the one that was cut off.
        #expect(queue.pending() == [
            .unmarkEpisode(id: 1, episodeId: 2, undo: true),
            .unmarkEpisode(id: 2, episodeId: 1, undo: true),
            .updateLibraryItem(id: 3, itemId: 7, status: "ON_HOLD", rating: nil, clearRating: nil),
        ])
    }

    @Test("what is taken back together stops at sign-out")
    func takeBackSignedOut() async {
        let offline = self.offline
        let gate = Gate()
        server.answers { _ in
            await gate.pass()
            return .done
        }
        async let together = offline.takeBack([3, 2, 1], undo: false)
        await gate.reached()
        await offline.clearLocalData()
        gate.open()

        // The rest would go out under whoever signs in next.
        let outcome = await together
        #expect(outcome.written == .failed(.unauthorised))
        #expect(server.changes == [Path.unmark(3)])
        #expect(queue.pending().isEmpty)
    }

    @Test("what is taken back together stops at the first refusal and says how far it got")
    func takeBackRefused() async {
        let offline = self.offline
        server.answers { $0.line == Path.unmark(2) ? .status(422) : .done }

        let outcome = await offline.takeBack([3, 2, 1], undo: false)

        #expect(outcome.done == 1)
        #expect(server.changes == [Path.unmark(3), Path.unmark(2)])
        #expect(queue.pending().isEmpty)
    }

    @Test("what a run gave up before sign-out is not counted for the next person")
    func lostBeforeSignOut() async {
        let offline = self.offline
        let gate = Gate()
        server.answers { request in
            // The first is refused at once; the second is with the server
            // when the person signs out.
            guard request.line != Path.unmark(1) else { return .status(422) }
            await gate.pass()
            return .done
        }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 2) }

        async let run = offline.sync()
        await gate.reached(1)
        await offline.clearLocalData()
        gate.open()

        let outcome = await run
        #expect(outcome.lost == 1)
        #expect(await offline.lostCount() == 0)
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
