import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// What the offline queue does with each answer to a queued change.
///
/// The rules are ``SyncEngine``'s. The one that costs the user something when
/// it is wrong: a change is dropped only when the server said no to *it*. An
/// answer that means "not now", or a session that could not be renewed just
/// then, keeps it for the next sync (#406).
struct OfflineSyncTests {

    /// A queue holding unmarks of episodes 1 to `count`, with ids 1 to `count`.
    private func queued(_ count: Int) -> MutationQueue {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        for episode in 1...count {
            queue.enqueue { id in .unmarkEpisode(id: id, episodeId: Int64(episode)) }
        }
        return queue
    }

    @Test("a successful drain empties the queue")
    func drained() async {
        let queue = queued(3)

        let outcome = await SyncEngine(queue: queue) { _ in nil }.sync()

        #expect(outcome.sent == 3)
        #expect(outcome.finished)
        #expect(queue.pending().isEmpty)
    }

    @Test("going offline mid-drain stops rather than skipping ahead")
    func offlineStops() async {
        let queue = queued(3)

        let outcome = await SyncEngine(queue: queue) { mutation in
            mutation.id == 1 ? nil : APIFailure.offline
        }.sync()

        #expect(outcome.sent == 1)
        #expect(outcome.stoppedOffline)
        // The failed one and everything behind it still wait, in order.
        #expect(queue.pending().map(\.id) == [2, 3])
    }

    @Test("a permanent rejection is dropped so it cannot block the queue", arguments: [400, 409, 422])
    func rejectionIsDropped(status: Int) async {
        let queue = queued(2)

        let outcome = await SyncEngine(queue: queue) { mutation in
            mutation.id == 1 ? APIFailure.unexpected(status: status, message: nil) : nil
        }.sync()

        #expect(outcome.dropped == 1)
        #expect(outcome.sent == 1)
        #expect(queue.pending().isEmpty)
    }

    @Test("not now is not no", arguments: [408, 425, 429])
    func notNow(status: Int) async {
        // The server, or something in front of it, asking for the same request
        // again later. Dropping a mark on one of these would lose it without a
        // word.
        let queue = queued(2)

        let outcome = await SyncEngine(queue: queue) { _ in
            APIFailure.unexpected(status: status, message: nil)
        }.sync()

        #expect(outcome.dropped == 0)
        #expect(outcome.stoppedTransient)
        // In order, too: the one behind it waits rather than overtaking.
        #expect(queue.pending().map(\.id) == [1, 2])
    }

    @Test("a server error keeps the change for later", arguments: [500, 503])
    func serverErrorKeeps(status: Int) async {
        let queue = queued(1)

        let outcome = await SyncEngine(queue: queue) { _ in
            APIFailure.unexpected(status: status, message: nil)
        }.sync()

        #expect(outcome.dropped == 0)
        #expect(outcome.stoppedTransient)
        #expect(queue.pending().count == 1)
    }

    @Test("a session that could not be renewed keeps the change for later")
    func renewalThatCouldNotBeMadeKeeps() async {
        // What a call fails as when its session could not be renewed just now
        // (SessionClient.renewal(for:)): never a status of the refresh's own
        // that would read as the server's answer to the mark.
        let queue = queued(1)
        let answer = ErrorResponse.error(429, nil, nil, NSError(domain: "test", code: 429))
        let stoppedBy = SessionClient.renewal(for: answer)
        guard case .unavailable(let failure) = stoppedBy else {
            Issue.record("a 429 from the refresh should be a renewal that could not be made")
            return
        }

        let outcome = await SyncEngine(queue: queue) { _ in failure }.sync()

        #expect(outcome.dropped == 0)
        #expect(outcome.stoppedTransient)
        #expect(queue.pending().count == 1)
    }

    @Test("an ended session stops the drain instead of burning the queue")
    func unauthorisedStops() async {
        let queue = queued(3)

        let outcome = await SyncEngine(queue: queue) { _ in APIFailure.unauthorised }.sync()

        #expect(outcome.stoppedUnauthorised)
        #expect(queue.pending().count == 3)
    }

    @Test("what was thrown away is told apart from what was only gone")
    func lostIsNotGone() async {
        // "Not found" for an unmark or a removal is the state the user asked
        // for. Any other refusal is something they did that will not happen,
        // and that they are owed a word about.
        let queue = queued(2)

        let outcome = await SyncEngine(queue: queue) { mutation in
            mutation.id == 1 ? APIFailure.notFound : .unexpected(status: 422, message: nil)
        }.sync()

        #expect(outcome.dropped == 2)
        #expect(outcome.lost == 1)
        #expect(queue.pending().isEmpty)
    }

    @Test("an answer the app cannot read is still an answer", arguments: [200, 201, 204])
    func unreadableIsDone(status: Int) async {
        // The server did what was asked; only this build cannot decode the
        // reply. Kept, it would be sent again on every sync for ever, each
        // time to the same end.
        let queue = queued(2)

        let outcome = await SyncEngine(queue: queue) { mutation in
            mutation.id == 1 ? APIFailure.unexpected(status: status, message: nil) : nil
        }.sync()

        #expect(outcome.sent == 2)
        #expect(outcome.lost == 0)
        #expect(outcome.finished)
        #expect(queue.pending().isEmpty)
    }

    @Test("a change queued while a run is sending goes out in the same run")
    func queuedDuringARun() async {
        let queue = queued(1)

        let outcome = await SyncEngine(queue: queue) { mutation in
            if mutation.id == 1 {
                queue.enqueue { id in .unmarkEpisode(id: id, episodeId: 2) }
            }
            return nil
        }.sync()

        #expect(outcome.sent == 2)
        #expect(queue.pending().isEmpty)
    }

    // MARK: A change the server keeps failing on (#412)

    /// The time, as the test sets it.
    private final class Clock: @unchecked Sendable {
        var now = Date(timeIntervalSince1970: 1_800_000_000)
    }

    /// One run in which change 1 fails on the server and every other change
    /// gets `others`.
    private func run(
        _ queue: MutationQueue, _ clock: Clock, others: APIFailure? = nil
    ) async -> SyncEngine.Outcome {
        await SyncEngine(queue: queue, now: { clock.now }) { mutation in
            mutation.id == 1 ? APIFailure.unexpected(status: 500, message: nil) : others
        }.sync()
    }

    /// Two changes, the first of which the server has failed on `tries` times
    /// over `hours`.
    private func queueWithAFailing(tries: Int, hours: Double, _ clock: Clock) async -> MutationQueue {
        let queue = queued(2)
        for attempt in 0..<tries {
            let outcome = await run(queue, clock)
            #expect(outcome.stoppedTransient)
            if attempt == 0 { clock.now += hours * 60 * 60 }
        }
        // The change behind it was never tried.
        #expect(queue.pending().map(\.id) == [1, 2])
        return queue
    }

    @Test("a change the server fails on for a day stops holding up the rest")
    func stuckIsPassedOverAndGivenUp() async {
        // One change the server cannot take used to block every change behind
        // it for good, with nobody the wiser. After a day and several tries
        // the ones behind it are tried, and when one gets through the server
        // evidently works: the failure belongs to that change, and it goes.
        let clock = Clock()
        let queue = await queueWithAFailing(tries: SyncEngine.stuckAfterTries - 1, hours: 24, clock)

        let outcome = await run(queue, clock)

        #expect(outcome.sent == 1)
        #expect(outcome.dropped == 1)
        #expect(outcome.lost == 1)
        #expect(outcome.finished)
        #expect(queue.pending().isEmpty)
    }

    @Test("while nothing gets through nothing is given up")
    func outageLosesNothing() async {
        // An outage of a day and more: every change fails, so none of them is
        // the problem, and none is thrown away.
        let clock = Clock()
        let queue = await queueWithAFailing(tries: SyncEngine.stuckAfterTries - 1, hours: 24, clock)

        let outcome = await run(queue, clock, others: .unexpected(status: 500, message: nil))

        #expect(outcome.dropped == 0)
        #expect(outcome.lost == 0)
        #expect(outcome.stoppedTransient)
        #expect(queue.pending().map(\.id) == [1, 2])
    }

    @Test("several failures within the day are not enough")
    func aBadAfternoon() async {
        let clock = Clock()
        let queue = await queueWithAFailing(tries: SyncEngine.stuckAfterTries + 3, hours: 23, clock)

        let outcome = await run(queue, clock)

        #expect(outcome.stoppedTransient)
        #expect(outcome.sent == 0)
        #expect(queue.pending().map(\.id) == [1, 2])
    }

    @Test("a day with too few tries is not enough")
    func openedTwiceInThreeDays() async {
        let clock = Clock()
        let queue = await queueWithAFailing(tries: SyncEngine.stuckAfterTries - 2, hours: 72, clock)

        let outcome = await run(queue, clock)

        #expect(outcome.stoppedTransient)
        #expect(outcome.sent == 0)
        #expect(queue.pending().map(\.id) == [1, 2])
    }

    @Test("an answer that could not be read is no proof that the server takes changes")
    func unreadableGivesNothingUp() async {
        let clock = Clock()
        let queue = await queueWithAFailing(tries: SyncEngine.stuckAfterTries - 1, hours: 24, clock)

        let outcome = await run(queue, clock, others: .unexpected(status: 200, message: nil))

        #expect(outcome.sent == 1)
        #expect(outcome.lost == 0)
        #expect(queue.pending().map(\.id) == [1])
    }

    @Test("a refusal behind it is no proof either")
    func refusalGivesNothingUp() async {
        // A refusal says the server is answering; it is the acceptance of a
        // change that shows it can take one.
        let clock = Clock()
        let queue = await queueWithAFailing(tries: SyncEngine.stuckAfterTries - 1, hours: 24, clock)

        let outcome = await run(queue, clock, others: .unexpected(status: 422, message: nil))

        #expect(outcome.lost == 1)
        #expect(outcome.stoppedTransient)
        #expect(queue.pending().map(\.id) == [1])
    }

    @Test("the count of failures does not outlive its change")
    func countsGoWithTheirChange() async {
        // Ids start again at 1 once the queue has emptied. A new change must
        // not inherit the failures of the one that had its number.
        let clock = Clock()
        let queue = queued(1)
        _ = await run(queue, clock)
        #expect(queue.attempts(of: 1)?.count == 1)

        _ = await SyncEngine(queue: queue) { _ in nil }.sync()
        #expect(queue.attempts(of: 1) == nil)

        queue.enqueue { id in .unmarkEpisode(id: id, episodeId: 2) }
        #expect(queue.pending().map(\.id) == [1])
        #expect(queue.attempts(of: 1) == nil)
    }

    @Test("the count of failures survives a relaunch and goes with the queue")
    func countsArePersisted() async {
        let store = InMemoryOfflineStore()
        let clock = Clock()
        let queue = MutationQueue(store: store)
        queue.enqueue { id in .unmarkEpisode(id: id, episodeId: 1) }
        _ = await run(queue, clock)
        _ = await run(queue, clock)

        #expect(MutationQueue(store: store).attempts(of: 1)?.count == 2)
        #expect(MutationQueue(store: store).attempts(of: 1)?.firstFailedAt == clock.now)

        // Signing out leaves nothing behind, the counts included.
        MutationQueue(store: store).clear()
        #expect(MutationQueue(store: store).attempts(of: 1) == nil)
    }

    @Test(
        "no connection, not now and an ended session are not failures of the server",
        arguments: [APIFailure.offline, .unexpected(status: 429, message: nil), .unauthorised]
    )
    func onlyServerFailuresCount(answer: APIFailure) async {
        // Weeks in a drawer without signal must not count against a change.
        let queue = queued(1)
        for _ in 0...SyncEngine.stuckAfterTries {
            _ = await SyncEngine(queue: queue) { _ in answer }.sync()
        }

        #expect(queue.attempts(of: 1) == nil)
    }
}
