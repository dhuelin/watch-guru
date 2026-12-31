import Foundation
import Testing
@testable import WatchGuru

/// What the queue on disk has to survive.
///
/// The queue is dropped wholesale when it cannot be decoded — the alternative,
/// retrying for ever against a decoder that cannot read it, wedges every later
/// sync. That makes its encoding a compatibility surface: a change that stops
/// an older build's entries decoding does not fail loudly, it silently throws
/// away the marks this layer exists to keep.
struct PendingMutationTests {

    private func encoded(_ mutations: [PendingMutation]) throws -> Data {
        try JSONEncoder().encode(mutations)
    }

    /// Re-encodes without one associated value, whatever it was called.
    ///
    /// Editing the JSON as text does not survive contact with the encoder:
    /// it writes the fields in no order this test may assume, so cutting a
    /// key out of the middle of the string leaves a stray comma and the
    /// result is not JSON at all. Removing it from the parsed object asks
    /// nothing of the spelling or the ordering.
    private func removing(_ field: String, from data: Data) throws -> Data {
        var entries = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] ?? []
        for index in entries.indices {
            // One key per entry, named for the case; taken as found rather
            // than hardcoded, since the name is the compiler's business.
            for (caseName, payload) in entries[index] {
                guard var fields = payload as? [String: Any] else { continue }
                fields.removeValue(forKey: field)
                entries[index][caseName] = fields
            }
        }
        return try JSONSerialization.data(withJSONObject: entries)
    }

    @Test("a mark queued before references existed still decodes")
    func olderEntriesStillDecode() throws {
        // The old shape is derived by removing the field rather than written
        // out by hand, so this stays a test about compatibility rather than
        // about how the compiler spells an enum's keys.
        let current = try encoded([
            .markEpisodeWatched(id: 1, episodeId: 4, titleId: 9, watchedAt: .now, clientRef: "dropped")
        ])

        let decoded = try JSONDecoder().decode(
            [PendingMutation].self, from: removing("clientRef", from: current))

        #expect(decoded.count == 1)
        guard case .markEpisodeWatched(_, let episodeId, _, _, let clientRef) = decoded[0] else {
            Issue.record("expected a mark, got \(decoded[0])")
            return
        }
        #expect(episodeId == 4)
        #expect(clientRef == nil)
    }

    @Test("a queued viewing keeps its reference across a relaunch")
    func referencesSurviveARelaunch() throws {
        // The reference is the whole mechanism: it is what lets the server
        // recognise a replay of a send that did arrive. One minted afresh on
        // each attempt would be the same as having none, and the viewing would
        // land twice — the second time as a rewatch.
        let data = try encoded([
            .logFilmWatched(id: 1, titleId: 9, watchedAt: .now, clientRef: "ref-1")
        ])

        let decoded = try JSONDecoder().decode([PendingMutation].self, from: data)

        guard case .logFilmWatched(_, let titleId, _, let clientRef) = decoded[0] else {
            Issue.record("expected a film viewing, got \(decoded[0])")
            return
        }
        #expect(titleId == 9)
        #expect(clientRef == "ref-1")
    }

    @Test("two viewings of one film are two entries")
    func viewingsAreNotCollapsed() {
        // The one place collapsing by title would be wrong: a film and its
        // rewatch are two things the user did, and the history is a record of
        // viewings rather than of films.
        let first = PendingMutation.logFilmWatched(id: 1, titleId: 9, watchedAt: .now, clientRef: "a")
        let second = PendingMutation.logFilmWatched(id: 2, titleId: 9, watchedAt: .now, clientRef: "b")

        #expect(first.target != second.target)
    }

    @Test("marking the same episode twice collapses to one entry")
    func marksOnOneEpisodeStillCollapse() {
        // Unchanged by the reference: the target is still the episode, so
        // toggling one on a train leaves one entry rather than forty.
        let first = PendingMutation.markEpisodeWatched(
            id: 1, episodeId: 4, titleId: 9, watchedAt: .now, clientRef: "a")
        let second = PendingMutation.markEpisodeWatched(
            id: 2, episodeId: 4, titleId: 9, watchedAt: .now, clientRef: "b")

        #expect(first.target == second.target)
    }

    @Test("a library update carries the rating as well as the status")
    func libraryUpdatesCarryTheirRating() throws {
        // Before the rating travelled with it, a rating chosen offline reached
        // the server as an update that set only the status -- silently losing
        // the thing the user had just chosen.
        let data = try encoded([
            .updateLibraryItem(id: 1, itemId: 7, status: "COMPLETED", rating: 8, clearRating: nil)
        ])

        let decoded = try JSONDecoder().decode([PendingMutation].self, from: data)

        guard case .updateLibraryItem(_, let itemId, let status, let rating, _) = decoded[0] else {
            Issue.record("expected a library update, got \(decoded[0])")
            return
        }
        #expect(itemId == 7)
        #expect(status == "COMPLETED")
        #expect(rating == 8)
    }

    @Test("a library update queued before ratings existed still decodes")
    func olderLibraryUpdatesStillDecode() throws {
        let current = try encoded([
            .updateLibraryItem(id: 1, itemId: 7, status: "COMPLETED", rating: 8, clearRating: nil)
        ])

        let decoded = try JSONDecoder().decode(
            [PendingMutation].self, from: removing("rating", from: current))

        guard case .updateLibraryItem(_, _, let status, let rating, _) = decoded[0] else {
            Issue.record("expected a library update, got \(decoded[0])")
            return
        }
        #expect(status == "COMPLETED")
        #expect(rating == nil)
    }

    @Test("clearing a rating survives the queue")
    func clearedRatingsAreQueued() throws {
        // Without the flag a rating cleared offline would replay as an empty
        // update, and the old score would come back when the screen reloads.
        let data = try encoded([
            .updateLibraryItem(id: 1, itemId: 7, status: nil, rating: nil, clearRating: true)
        ])

        let decoded = try JSONDecoder().decode([PendingMutation].self, from: data)

        guard case .updateLibraryItem(_, _, _, let rating, let clearRating) = decoded[0] else {
            Issue.record("expected a library update, got \(decoded[0])")
            return
        }
        #expect(rating == nil)
        #expect(clearRating == true)
    }

    @Test("a library update queued before ratings could be cleared still decodes")
    func updatesWithoutClearRatingStillDecode() throws {
        let current = try encoded([
            .updateLibraryItem(id: 1, itemId: 7, status: "COMPLETED", rating: 8, clearRating: nil)
        ])

        let decoded = try JSONDecoder().decode(
            [PendingMutation].self, from: removing("clearRating", from: current))

        guard case .updateLibraryItem(_, _, _, let rating, let clearRating) = decoded[0] else {
            Issue.record("expected a library update, got \(decoded[0])")
            return
        }
        #expect(rating == 8)
        #expect(clearRating == nil)
    }

    // MARK: What a later change keeps of an earlier one (#412)

    /// The one library update left in a queue.
    private func update(in queue: MutationQueue) -> (status: String?, rating: Double?, clearRating: Bool?)? {
        let pending = queue.pending()
        guard pending.count == 1, case .updateLibraryItem(_, _, let status, let rating, let clear) = pending[0]
        else { return nil }
        return (status, rating, clear)
    }

    @Test("a season marked again keeps the first mark and its time (#696)")
    func aSeasonMarkedAgain() {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        let evenings = [100, 200, 300].map { Date(timeIntervalSince1970: $0) }
        queue.enqueue { .markSeasonWatched(id: $0, titleId: 9, seasonNumber: 1, watchedAt: evenings[0]) }
        // A second tap: the same mark.
        queue.enqueue { .markSeasonWatched(id: $0, titleId: 9, seasonNumber: 1, watchedAt: evenings[1]) }
        #expect(queue.pending() == [
            .markSeasonWatched(id: 1, titleId: 9, seasonNumber: 1, watchedAt: evenings[0])
        ])

        // One episode taken back, and the season marked once more: only that
        // episode is of the later evening.
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 3) }
        queue.enqueue { .markSeasonWatched(id: $0, titleId: 9, seasonNumber: 1, watchedAt: evenings[2]) }

        #expect(queue.pending() == [
            .markSeasonWatched(id: 1, titleId: 9, seasonNumber: 1, watchedAt: evenings[0]),
            .unmarkEpisode(id: 2, episodeId: 3),
            .markSeasonWatched(id: 3, titleId: 9, seasonNumber: 1, watchedAt: evenings[2])
        ])
    }

    @Test("a rating that waits is carried into the status change that replaces it")
    func aRatingSurvivesAStatusChange() {
        // A change to a library entry says only what it changes. Rated in the
        // tunnel, then moved to Watched: replacing one with the other used to
        // lose the rating without a word.
        let queue = MutationQueue(store: InMemoryOfflineStore())
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: nil, rating: 8, clearRating: nil) }
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: "COMPLETED", rating: nil, clearRating: nil) }

        #expect(update(in: queue)?.status == "COMPLETED")
        #expect(update(in: queue)?.rating == 8)
    }

    @Test("a status that waits is carried into the rating that replaces it")
    func aStatusSurvivesARating() {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: "COMPLETED", rating: nil, clearRating: nil) }
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: nil, rating: nil, clearRating: true) }

        #expect(update(in: queue)?.status == "COMPLETED")
        #expect(update(in: queue)?.clearRating == true)
        #expect(update(in: queue)?.rating == nil)
    }

    @Test("the later of two ratings is the rating")
    func theLaterRatingWinsWhole() {
        // A rating and taking it back are one answer to one question, so the
        // later one wins whole: a cleared rating does not come back as the
        // score it cleared, and a new score does not stay cleared.
        let queue = MutationQueue(store: InMemoryOfflineStore())
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: nil, rating: 8, clearRating: nil) }
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: nil, rating: nil, clearRating: true) }
        #expect(update(in: queue)?.rating == nil)
        #expect(update(in: queue)?.clearRating == true)

        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: nil, rating: 6, clearRating: nil) }
        #expect(update(in: queue)?.rating == 6)
        #expect(update(in: queue)?.clearRating != true)
    }

    @Test("a change to another entry carries nothing over")
    func otherEntriesAreLeftAlone() {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 7, status: nil, rating: 8, clearRating: nil) }
        queue.enqueue { .updateLibraryItem(id: $0, itemId: 8, status: "COMPLETED", rating: nil, clearRating: nil) }

        let pending = queue.pending()
        #expect(pending.count == 2)
        #expect(pending.last == .updateLibraryItem(id: 2, itemId: 8, status: "COMPLETED", rating: nil, clearRating: nil))
    }

    // MARK: One viewing, however often it is tapped (#412)

    @Test("an episode marked again while its mark waits is the mark that waits")
    func theSameEpisodeIsTheSameViewing() {
        // A second tap on an episode whose mark waits is that same viewing:
        // a card that still offered it, or the widget. Whatever reference
        // and time the second one came with, the first stays as it is, so
        // the server files one viewing; and it stays where it is, since
        // moved to the back it would be sent after the changes made after it.
        let queue = MutationQueue(store: InMemoryOfflineStore())
        let watchedAt = Date(timeIntervalSince1970: 1_800_000_000)
        queue.enqueue { .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: watchedAt, clientRef: "a") }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 7) }
        let again = queue.enqueue {
            .markEpisodeWatched(
                id: $0, episodeId: 5, titleId: 9, watchedAt: watchedAt.addingTimeInterval(60), clientRef: "b")
        }

        #expect(again == .markEpisodeWatched(id: 1, episodeId: 5, titleId: 9, watchedAt: watchedAt, clientRef: "a"))
        #expect(queue.pending().map(\.id) == [1, 2])
        #expect(queue.pending().first == again)
    }

    @Test("an unmark takes back what was said about the viewing")
    func unmarkedAfterAReview() {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        queue.enqueue { .reviewEpisode(id: $0, episodeId: 5, rating: 4, mood: nil, note: nil) }
        queue.enqueue { .reviewEpisode(id: $0, episodeId: 5, rating: nil, mood: "MEH", note: "Later words") }
        let other = queue.enqueue { .reviewEpisode(id: $0, episodeId: 6, rating: 9, mood: nil, note: nil) }
        // The later one says it all.
        #expect(queue.pending().count == 2)

        let unmark = queue.enqueue { .unmarkEpisode(id: $0, episodeId: 5) }

        #expect(queue.pending() == [other, unmark])
    }

    @Test("an undo behind an unmark that waits leaves the episode unwatched, as was said before")
    func undoneAfterAnUnmark() {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 5) }
        queue.enqueue { .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: .now, clientRef: "a") }
        let undone = queue.enqueue { .unmarkEpisode(id: $0, episodeId: 5, undo: true) }
        #expect(undone == .unmarkEpisode(id: undone.id, episodeId: 5))
        #expect(queue.pending() == [undone])

        // With nothing said before, it stays an undo.
        queue.enqueue { .markEpisodeWatched(id: $0, episodeId: 6, titleId: 9, watchedAt: .now, clientRef: "b") }
        let alone = queue.enqueue { .unmarkEpisode(id: $0, episodeId: 6, undo: true) }
        #expect(alone == .unmarkEpisode(id: alone.id, episodeId: 6, undo: true))
    }

    @Test("an unmark queued by an older version still decodes, and is no undo")
    func unmarkOfAnOlderVersion() throws {
        let stored = Data(#"[{"unmarkEpisode":{"id":3,"episodeId":5}}]"#.utf8)
        #expect(try JSONDecoder().decode([PendingMutation].self, from: stored) == [.unmarkEpisode(id: 3, episodeId: 5)])
    }

    @Test("an episode unmarked and marked again is a new viewing")
    func unmarkedAndMarkedAgain() {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        let watchedAt = Date(timeIntervalSince1970: 1_800_000_000)
        queue.enqueue { .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: watchedAt, clientRef: "a") }
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 5) }
        let again = queue.enqueue {
            .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: watchedAt, clientRef: "b")
        }

        // The unmark goes first (#567): the server may hold a viewing from
        // before, the first mark perhaps, if only its answer was lost.
        #expect(again.episodeMark?.clientRef == "b")
        #expect(queue.pending() == [.unmarkEpisode(id: 2, episodeId: 5), again])

        // A second tap is still the mark that waits.
        let third = queue.enqueue {
            .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: watchedAt, clientRef: "c")
        }
        #expect(third == again)
        #expect(queue.pending().count == 2)
    }

    @Test("an episode toggled over and over never fills the queue")
    func toggledOverAndOver() {
        let queue = MutationQueue(store: InMemoryOfflineStore())
        for round in 0..<20 {
            queue.enqueue {
                .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: .now, clientRef: "\(round)")
            }
            queue.enqueue { .unmarkEpisode(id: $0, episodeId: 5) }
        }

        #expect(queue.pending().map(\.target) == ["episode:5"])
        #expect(queue.pending().first?.episodeMark == nil)
    }

    @Test("a change joins the queue only behind one that waits")
    func behindWaitingOnly() {
        // For whoever would otherwise send the change directly. Looked at
        // and written in one step, so the answer cannot be out of date.
        let queue = MutationQueue(store: InMemoryOfflineStore())
        #expect(queue.enqueueBehindWaiting { .unmarkEpisode(id: $0, episodeId: 1) } == nil)
        #expect(queue.pending().isEmpty)

        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }
        let behind = queue.enqueueBehindWaiting { .unmarkEpisode(id: $0, episodeId: 2) }
        #expect(behind == .unmarkEpisode(id: 2, episodeId: 2))
        #expect(queue.pending().map(\.id) == [1, 2])
    }

    @Test("a mark that joins behind its own waiting mark adds nothing")
    func behindItsOwnMark() {
        // What the widget does with a second tap while the first mark waits.
        let queue = MutationQueue(store: InMemoryOfflineStore())
        let watchedAt = Date(timeIntervalSince1970: 1_800_000_000)
        queue.enqueue { .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: watchedAt, clientRef: "a") }

        let again = queue.enqueueBehindWaiting {
            .markEpisodeWatched(id: $0, episodeId: 5, titleId: 9, watchedAt: .now, clientRef: "b")
        }

        #expect(again?.episodeMark?.clientRef == "a")
        #expect(queue.pending().count == 1)
    }

    // MARK: What a mark deals with on Up Next (#412)

    @Test("a mark of one episode covers the card that offers it, a catch-up or a season the series")
    func whatAMarkCovers() {
        let one = PendingMutation.markEpisodeWatched(
            id: 1, episodeId: 11, titleId: 1, watchedAt: .now, clientRef: "a").watched
        #expect(one?.covers(titleId: 1, episodeId: 11) == true)
        // The next episode of the same series is still to be watched.
        #expect(one?.covers(titleId: 1, episodeId: 12) == false)

        // Up to episode 15: the card offers 12, which the mark covers, and
        // only the server can say what comes after.
        let upTo = PendingMutation.markWatchedUpTo(id: 2, episodeId: 15, titleId: 1).watched
        #expect(upTo?.covers(titleId: 1, episodeId: 12) == true)
        #expect(upTo?.covers(titleId: 2, episodeId: 21) == false)

        let season = PendingMutation.markSeasonWatched(id: 3, titleId: 1, seasonNumber: 2).watched
        #expect(season?.covers(titleId: 1, episodeId: 12) == true)
        #expect(season?.covers(titleId: 2, episodeId: 21) == false)

        // Not marks: nothing on Up Next is dealt with by them.
        #expect(PendingMutation.unmarkEpisode(id: 4, episodeId: 11).watched == nil)
        #expect(PendingMutation.removeFromLibrary(id: 5, itemId: 1).watched == nil)
    }

    @Test("a catch-up queued before it named its series still decodes, and covers its own episode")
    func olderCatchUpsStillDecode() throws {
        let current = try encoded([.markWatchedUpTo(id: 1, episodeId: 15, titleId: 9)])

        let decoded = try JSONDecoder().decode(
            [PendingMutation].self, from: removing("titleId", from: current))

        #expect(decoded == [.markWatchedUpTo(id: 1, episodeId: 15, titleId: nil)])
        // Without the series it can only speak for the episode it names.
        #expect(decoded[0].watched?.covers(titleId: 9, episodeId: 15) == true)
        #expect(decoded[0].watched?.covers(titleId: 9, episodeId: 12) == false)
    }

    // MARK: Changes that were given up (#412)

    @Test("the count of changes given up is kept until it has been shown")
    func lostIsKept() {
        // The run that gives a change up may be the last thing the app does
        // before it is closed. The notice is still owed at the next launch.
        let store = InMemoryOfflineStore()
        let queue = MutationQueue(store: store)
        #expect(queue.lost() == 0)

        #expect(queue.addLost(2) == 2)
        #expect(MutationQueue(store: store).addLost(1) == 3)
        #expect(MutationQueue(store: store).lost() == 3)

        queue.lostShown()
        #expect(MutationQueue(store: store).lost() == 0)
    }

    @Test("the count of changes given up goes with the queue at sign-out")
    func lostGoesWithTheQueue() {
        let store = InMemoryOfflineStore()
        let queue = MutationQueue(store: store)
        queue.addLost(2)

        queue.clear()

        #expect(MutationQueue(store: store).lost() == 0)
    }

    @Test("a queue that cannot be read takes its counts of failures with it")
    func anUnreadableQueueTakesItsCounts() {
        // Ids start again at 1 after it, and a new change must not inherit
        // the failures of the one that had its number.
        let store = InMemoryOfflineStore()
        let queue = MutationQueue(store: store)
        queue.enqueue { .unmarkEpisode(id: $0, episodeId: 1) }
        _ = queue.failed(id: 1, at: .now)
        #expect(queue.attempts(of: 1)?.count == 1)

        store.write("pending-mutations.json", Data("not a queue".utf8))

        #expect(queue.pending().isEmpty)
        #expect(queue.attempts(of: 1) == nil)
    }
}
