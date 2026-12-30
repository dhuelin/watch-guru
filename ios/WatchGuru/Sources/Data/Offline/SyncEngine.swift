import Foundation

/// Sends queued changes to the server, oldest first.
///
/// The rules are the whole point, and each is a bug if inverted:
///
/// - **In order, and stop at the first offline failure.** Skipping a stuck
///   mutation to make progress on later ones applies them out of order — an
///   unmark landing before the mark it was meant to undo leaves the episode
///   watched.
/// - **A rejection is permanent; drop it.** A 404 for an episode that no longer
///   exists will not succeed on the tenth attempt, and keeping it blocks every
///   mutation behind it for ever.
/// - **A server error is transient; keep it.** The user's work is not thrown
///   away because the server had a bad minute. The same goes for 408, 425 and
///   429: the server did not say no to the change, it said not now. And for a
///   409, which this server answers when the very same change is being filed
///   at that moment (the request the app stopped waiting for, still at work):
///   the next try finds it done.
/// - **No answer is not the server's failure.** A request that was cancelled,
///   or never reached the server, says nothing about the change. The run
///   stops and nothing is counted against it.
/// - **But not for ever (#412).** A change the server has failed on for a day,
///   over several tries, no longer holds up the ones behind it: they are
///   tried, and when one of them is accepted the server evidently works, so
///   the failure belongs to that one change and it is given up. While nothing
///   gets through, nothing is given up: an outage costs no one their changes.
/// - **An answer the app cannot read is still an answer.** The server said
///   yes and did the work; only this version of the app cannot decode what
///   came back, and sending the change again would get the same reply every
///   time.
struct SyncEngine: Sendable {

    /// Request timeout, too early, too many requests: 4xx that mean "later",
    /// not "no".
    static let notNow = RetryLater.statuses

    /// Conflict. From this server: two requests for the same change arrived
    /// together and the other one is doing the work. Counted like a server
    /// failure rather than as "not now", so that a conflict that never
    /// clears cannot hold the queue for ever.
    static let beingFiled = 409

    /// How many runs must have ended on a server failure for one change...
    static let stuckAfterTries = 5
    /// ...and for how long, before the changes behind it are tried.
    static let stuckAfter: TimeInterval = 24 * 60 * 60

    /// What happened, so a caller can decide whether to refresh or say "still
    /// offline".
    struct Outcome: Equatable, Sendable {
        /// Changes the server accepted.
        var sent = 0
        /// Changes removed without the server accepting them: refused, or
        /// given up.
        var dropped = 0
        /// Those of `dropped` the user should hear about: refused, given up
        /// after a day of server failures, or a mark or an add of something
        /// the server no longer knows. Something they did was discarded.
        var lost = 0
        var stoppedOffline = false
        var stoppedUnauthorised = false
        var stoppedTransient = false

        var finished: Bool { !stoppedOffline && !stoppedUnauthorised && !stoppedTransient }
    }

    let queue: MutationQueue

    /// The time, for telling how long the server has failed on a change.
    let now: @Sendable () -> Date

    /// Performs one mutation. Injected so the rules above are testable without
    /// a network.
    ///
    /// `@Sendable`, and the struct with it: `sync()` is async, so calling it
    /// from an actor sends this value to a nonisolated executor. Without the
    /// conformance that is "sending value of non-Sendable type 'SyncEngine'
    /// risks causing data races" -- which is a fair complaint rather than
    /// pedantry, since the closure is what actually touches shared state.
    let send: @Sendable (PendingMutation) async -> APIFailure?

    init(
        queue: MutationQueue,
        now: @escaping @Sendable () -> Date = { .now },
        send: @escaping @Sendable (PendingMutation) async -> APIFailure?
    ) {
        self.queue = queue
        self.now = now
        self.send = send
    }

    func sync() async -> Outcome {
        var outcome = Outcome()
        // Changes the server keeps failing on, passed over in this run. They
        // are given up only once something behind them is accepted.
        var passedOver: [Int64] = []
        var tried: Set<Int64> = []

        // Again from the top while there is something new: a change queued
        // while this run was sending must not wait for the next foreground.
        while true {
            let batch = queue.pending().filter { !tried.contains($0.id) }
            if batch.isEmpty { break }

            for mutation in batch {
                tried.insert(mutation.id)
                var answer = Answer(await send(mutation))
                // Whatever a cancelled run was told instead of an answer, it
                // was not the server failing on the change.
                if answer == .failed, Task.isCancelled { answer = .offline }
                switch answer {
                case .accepted:
                    queue.remove(id: mutation.id)
                    outcome.sent += 1
                    // The server works, so what it kept failing on is not
                    // coming back.
                    for id in passedOver { queue.remove(id: id) }
                    outcome.dropped += passedOver.count
                    outcome.lost += passedOver.count
                    passedOver = []

                // Done, as far as anyone can tell. Not taken as proof that
                // the server takes changes, though, the same as on Android,
                // where this answer can also mean a request the app could
                // not write.
                case .unreadable:
                    queue.remove(id: mutation.id)
                    outcome.sent += 1

                // What a 404 says is that the thing is gone. For an unmark
                // or a removal that is the state the user asked for, and
                // nothing is lost. For a mark or an add it is not: what they
                // did was not recorded.
                case .gone:
                    queue.remove(id: mutation.id)
                    outcome.dropped += 1
                    if mutation.missedWhenGone { outcome.lost += 1 }

                // The server understood and said no. Retrying cannot change
                // that, and keeping it blocks the queue.
                case .refused:
                    queue.remove(id: mutation.id)
                    outcome.dropped += 1
                    outcome.lost += 1

                // Still no network, or no answer for another reason that
                // is not the server's. Everything after this has to wait its
                // turn, so stop rather than reorder.
                case .offline:
                    outcome.stoppedOffline = true
                    return outcome

                // The session died mid-sync. Nothing queued can succeed until
                // the user signs in again, and continuing would collect 401s
                // for every entry and achieve nothing.
                case .unauthorised:
                    outcome.stoppedUnauthorised = true
                    return outcome

                case .notNow:
                    outcome.stoppedTransient = true
                    return outcome

                // Transient until proven otherwise: the user's work is not
                // thrown away on a server having a bad minute, or a bad
                // afternoon.
                case .failed:
                    guard stuck(mutation) else {
                        outcome.stoppedTransient = true
                        return outcome
                    }
                    passedOver.append(mutation.id)
                }
            }
        }
        // Passed over, and nothing behind them got through: they wait, so the
        // run did not finish.
        outcome.stoppedTransient = !passedOver.isEmpty
        return outcome
    }

    /// What an answer means for the change it answers.
    private enum Answer {
        case accepted, unreadable, gone, refused, offline, unauthorised, notNow, failed

        init(_ failure: APIFailure?) {
            switch failure {
            case nil: self = .accepted
            case .offline: self = .offline
            case .unauthorised: self = .unauthorised
            case .notFound: self = .gone
            case .upstream: self = .failed
            // Never the answer to a change; it asks to wait all the same.
            case .paused: self = .notNow
            case .unexpected(let status, _):
                guard let status else {
                    // No answer to this change at all: a session that could
                    // not be renewed just then, or something that went wrong
                    // here.
                    self = .failed
                    return
                }
                if status < 0 {
                    // One of the client's or URLSession's own numbers for a
                    // request that got no answer: cancelled, or failed
                    // before it was sent or before anything came back. Not
                    // the server's doing, so the run stops and nothing is
                    // counted (#412).
                    self = .offline
                } else if (200..<300).contains(status) {
                    // The server did it; the app could not read the reply.
                    self = .unreadable
                } else if SyncEngine.notNow.contains(status) {
                    self = .notNow
                } else if status == SyncEngine.beingFiled {
                    // The same change is being filed right now: not a no.
                    self = .failed
                } else if (400..<500).contains(status) {
                    self = .refused
                } else {
                    // 5xx.
                    self = .failed
                }
            }
        }
    }

    /// Notes one more failed run for this change, and says whether the
    /// changes behind it may now be tried.
    private func stuck(_ mutation: PendingMutation) -> Bool {
        let time = now()
        let attempts = queue.failed(id: mutation.id, at: time)
        return attempts.count >= Self.stuckAfterTries
            && time.timeIntervalSince(attempts.firstFailedAt) >= Self.stuckAfter
    }
}
