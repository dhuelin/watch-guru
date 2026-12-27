import Foundation

/// The changes waiting to reach the server, in the order they were made.
///
/// Persisted, because the case this exists for is a user who marks three
/// episodes on a train and then closes the app. Losing those is worse than
/// never having accepted them — which is also why this one file is written to
/// Documents rather than Caches: the system must not reclaim it.
final class MutationQueue: @unchecked Sendable {

    private static let fileName = "pending-mutations.json"
    /// How often the server failed on a change. Beside the queue rather than
    /// in it: the queue's file is read by every version of the app, and by
    /// the widget, and an older one must still find the list of changes it
    /// knows. A file it has never heard of costs it nothing.
    private static let attemptsFileName = "pending-attempts.json"

    private let store: OfflineStore
    private let lock = NSLock()

    init(store: OfflineStore) {
        self.store = store
    }

    /// Appends a mutation and returns it with its assigned id.
    ///
    /// Collapsing happens here rather than at replay time so the queue never
    /// grows unboundedly offline: toggling one episode forty times leaves one
    /// entry, not forty. Safe only because these operations are absolute rather
    /// than relative — "unmark episode 5" does not depend on what preceded it.
    @discardableResult
    func enqueue(_ build: (Int64) -> PendingMutation) -> PendingMutation {
        lock.withLock {
            let current = load()
            let built = build((current.map(\.id).max() ?? 0) + 1)
            let earlier = current.filter { $0.target == built.target }
            // The same viewing asked for again (#412) is already here, and
            // stays where it is in the order: moved to the back, it would be
            // sent after changes the user made after it.
            if let ref = built.episodeMark?.clientRef,
               let same = earlier.last(where: { $0.episodeMark?.clientRef == ref }) {
                return same
            }
            // A later change replaces an earlier one on the same target. The
            // one exception (#412): a change to a library entry says only
            // what it changes, so a rating that waits is carried into the
            // status change that replaces it instead of being lost with it.
            let mutation = earlier.reduce(built) { later, before in later.carrying(before) }
            save(current.filter { $0.target != built.target } + [mutation])
            return mutation
        }
    }

    /// The mark of this episode that still waits, if one does.
    ///
    /// A second mark of the same episode is the same viewing as long as the
    /// first has not reached the server (a card that still showed it, a tap
    /// on the widget), so it is sent under the first one's reference and time
    /// and the server files one viewing, not a viewing and a rewatch (#412).
    func waitingMark(episodeId: Int64) -> (watchedAt: Date, clientRef: String?)? {
        lock.withLock {
            load().compactMap(\.episodeMark).last { $0.episodeId == episodeId }
                .map { ($0.watchedAt, $0.clientRef) }
        }
    }

    func pending() -> [PendingMutation] {
        lock.withLock { load().sorted { $0.id < $1.id } }
    }

    func remove(id: Int64) {
        lock.withLock { save(load().filter { $0.id != id }) }
    }

    func clear() {
        lock.withLock {
            store.delete(Self.fileName)
            store.delete(Self.attemptsFileName)
        }
    }

    // MARK: - Changes the server keeps failing on (#412)

    /// How often the server has failed on one change, and since when.
    struct Attempts: Codable, Equatable, Sendable {
        let id: Int64
        /// Sync runs that ended on a server failure for this change.
        let count: Int
        let firstFailedAt: Date

        /// No use counting past what any rule asks about.
        static let countedUpTo = 1_000
    }

    /// Notes that the server failed on this change once more, and says how
    /// often and since when.
    func failed(id: Int64, at now: Date) -> Attempts {
        lock.withLock {
            let all = attempts()
            let before = all.first { $0.id == id }
            let noted = Attempts(
                id: id,
                count: min((before?.count ?? 0) + 1, Attempts.countedUpTo),
                firstFailedAt: before?.firstFailedAt ?? now
            )
            saveAttempts(all.filter { $0.id != id } + [noted])
            return noted
        }
    }

    /// How often the server has failed on this change so far.
    func attempts(of id: Int64) -> Attempts? {
        lock.withLock { attempts().first { $0.id == id } }
    }

    private func attempts() -> [Attempts] {
        guard let data = store.read(Self.attemptsFileName) else { return [] }
        // Unreadable: start counting again. The changes themselves are in
        // the other file and are not touched.
        return (try? JSONDecoder().decode([Attempts].self, from: data)) ?? []
    }

    private func saveAttempts(_ attempts: [Attempts]) {
        guard !attempts.isEmpty, let data = try? JSONEncoder().encode(attempts) else {
            store.delete(Self.attemptsFileName)
            return
        }
        store.write(Self.attemptsFileName, data)
    }

    private func load() -> [PendingMutation] {
        guard let data = store.read(Self.fileName) else { return [] }
        guard let decoded = try? JSONDecoder().decode([PendingMutation].self, from: data) else {
            // Written by a version that knew different mutation cases.
            // Dropping it loses work, which is bad; retrying for ever against a
            // decoder that cannot read it is worse, and wedges every later sync.
            store.delete(Self.fileName)
            return []
        }
        return decoded
    }

    private func save(_ mutations: [PendingMutation]) {
        if mutations.isEmpty {
            store.delete(Self.fileName)
        } else if let data = try? JSONEncoder().encode(mutations) {
            store.write(Self.fileName, data)
        } else {
            return
        }
        // Ids start again at 1 once the queue has emptied, so a count must
        // never outlive its change: the next change with that id would
        // inherit it.
        let waiting = Set(mutations.map(\.id))
        let counted = attempts()
        let kept = counted.filter { waiting.contains($0.id) }
        if kept.count != counted.count { saveAttempts(kept) }
    }
}
