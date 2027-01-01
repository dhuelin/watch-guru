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
    /// How many changes were given up and not yet told to the user (#412).
    private static let lostFileName = "pending-lost.txt"

    private let store: OfflineStore
    private let lock = NSLock()

    init(store: OfflineStore) {
        self.store = store
    }

    /// Everything here reads, changes and writes a file. The app has several
    /// callers of its own, and the widget is one in another process.
    private func locked<T>(_ body: () -> T) -> T {
        lock.withLock { store.exclusively(body) }
    }

    /// Appends a mutation and returns it with its assigned id.
    ///
    /// Collapsing happens here rather than at replay time so the queue never
    /// grows unboundedly offline: toggling one episode forty times leaves two
    /// entries, not forty. Safe only because these operations are absolute rather
    /// than relative — "unmark episode 5" does not depend on what preceded it.
    @discardableResult
    func enqueue(_ build: (Int64) -> PendingMutation) -> PendingMutation {
        locked { add(build, to: load()) }
    }

    /// Queues a change only if others already wait, behind them.
    ///
    /// For whoever may otherwise send a change directly: never past one that
    /// waits (#412). The app sends what is queued in the order it was made,
    /// and a change sent ahead of, say, an unmark that waits would be undone
    /// by it later. Looked at and written under one lock, so the queue
    /// cannot empty or fill between the two.
    ///
    /// - Returns: the change as it waits, or nil when nothing waits and the
    ///   change may be sent.
    @discardableResult
    func enqueueBehindWaiting(_ build: (Int64) -> PendingMutation) -> PendingMutation? {
        locked {
            let current = load()
            return current.isEmpty ? nil : add(build, to: current)
        }
    }

    /// Only ever called under the lock.
    private func add(_ build: (Int64) -> PendingMutation, to current: [PendingMutation]) -> PendingMutation {
        let built = build((current.map(\.id).max() ?? 0) + 1)
        let earlier = current.filter { waiting in
            if waiting.target == built.target { return true }
            // An unmark also takes back what was said about the viewing.
            if case .unmarkEpisode(_, let unmarked, _) = built,
               case .reviewEpisode(_, let reviewed, _, _, _) = waiting {
                return unmarked == reviewed
            }
            return false
        }
        // A mark of an episode whose mark already waits is that same viewing
        // (#412): a card that still offered it, a second tap on the widget.
        // The one that waits stays as it is, with its reference and its
        // time, so the server files one viewing; and it stays where it is in
        // the order, since moved to the back it would be sent after changes
        // the user made after it. Decided here, under the queue's own lock,
        // so that no second mark can slip in between the look and the write.
        if built.episodeMark != nil, let same = earlier.last(where: { $0.episodeMark != nil }) {
            return same
        }
        // The same season, or the same "up to here", marked twice in a row is
        // one mark. With something in between (an episode unmarked again) the
        // later one goes behind: replacing the first, it would give every
        // episode its own later time (#696).
        if built.marksRange, let last = current.max(by: { $0.id < $1.id }), last.target == built.target {
            return last
        }
        // A later change replaces an earlier one on the same target. Two more
        // exceptions. An unmark that waits stays, and the mark goes behind it
        // (#567): the server may still hold a viewing from before, and a mark
        // on its own would be filed as a second one. An unmark takes back
        // everything, so it does replace whatever waits for its episode.
        let superseded = built.episodeMark == nil && !built.marksRange ? earlier : []
        // The other (#412): a change to a library entry says only what it
        // changes, so a rating that waits is carried into the status change
        // that replaces it instead of being lost with it. Newest first, so
        // that what was said last is what is kept.
        let mutation = superseded.sorted { $0.id > $1.id }.reduce(built) { later, before in later.carrying(before) }
        let gone = Set(superseded.map(\.id))
        save(current.filter { !gone.contains($0.id) } + [mutation])
        return mutation
    }

    func pending() -> [PendingMutation] {
        locked { load().sorted { $0.id < $1.id } }
    }

    func remove(id: Int64) {
        locked { save(load().filter { $0.id != id }) }
    }

    func clear() {
        locked {
            store.delete(Self.fileName)
            store.delete(Self.attemptsFileName)
            store.delete(Self.lostFileName)
        }
    }

    // MARK: - Changes that were given up (#412)

    /// Changes that were given up and that the user has not been told about
    /// yet.
    ///
    /// Kept on disk like the queue: the run that gives a change up may be
    /// cut short by the app being closed, and a notice that only the next
    /// launch can show must still be there at the next launch.
    func lost() -> Int {
        locked { readLost() }
    }

    /// Adds to ``lost()`` and returns the new count.
    @discardableResult
    func addLost(_ more: Int) -> Int {
        locked {
            let count = readLost() + max(0, more)
            if count > 0 {
                store.write(Self.lostFileName, Data(String(count).utf8))
            } else {
                store.delete(Self.lostFileName)
            }
            return count
        }
    }

    /// The user has been told.
    func lostShown() {
        locked { store.delete(Self.lostFileName) }
    }

    private func readLost() -> Int {
        guard let data = store.read(Self.lostFileName),
              let count = Int(String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines))
        else { return 0 }
        return max(0, count)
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
        locked {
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
        locked { attempts().first { $0.id == id } }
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
            // Its counts go with it: ids start again at 1, and the next
            // change must not inherit the failures of one it never was.
            store.delete(Self.attemptsFileName)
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
