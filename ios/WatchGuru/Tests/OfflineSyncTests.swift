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
}
