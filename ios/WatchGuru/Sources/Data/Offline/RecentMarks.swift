import Foundation

/// The marks the server took a moment ago (#412).
///
/// The queue says which marks still wait. This says which ones have just
/// stopped waiting, because for a short while after a mark is accepted the
/// app can still be holding, or be about to receive, an Up Next list that was
/// made without it:
///
/// - A list asked for before the mark was accepted may arrive after it. It
///   names the episode as next, and nothing in the queue says otherwise any
///   more. ``without(since:_:at:titleId:episodeId:)`` takes such an episode
///   out again.
/// - A card that is still on screen can be tapped. That tap is the same
///   viewing, so it is sent under the same reference and the server answers
///   with the viewing it already has (``viewing(of:at:)``).
///
/// In memory only, and only for ``keptFor``: longer than any request can take
/// to answer. After that every list the app can hold was asked for after the
/// mark, and a second mark of the episode is a rewatch, as it should be.
///
/// A plain value: the offline client is an actor and keeps it to itself.
struct RecentMarks {

    /// What names one viewing to the server.
    struct Viewing: Equatable, Sendable {
        let clientRef: String
        let watchedAt: Date
    }

    /// How long a mark is remembered. A request gives up after a minute at
    /// most, so a list asked for before a mark was accepted has arrived or
    /// failed well within this.
    static let keptFor: TimeInterval = 2 * 60

    private struct Entry {
        let order: Int
        let at: Date
        let watched: PendingMutation.Watched
        let viewing: Viewing?
    }

    private var order = 0
    private var entries: [Entry] = []

    /// A point to compare later marks with. Taken before a list is asked
    /// for, and handed back to `without` when the list arrives.
    var moment: Int { order }

    /// The server has taken a mark.
    ///
    /// - Parameter viewing: its reference and time, for a mark of one episode.
    mutating func accepted(_ watched: PendingMutation.Watched, viewing: Viewing? = nil, at now: Date = .now) {
        prune(now)
        order += 1
        entries.append(Entry(order: order, at: now, watched: watched, viewing: viewing))
    }

    /// The viewing this episode was marked as a moment ago, if it was.
    mutating func viewing(of episodeId: Int64, at now: Date = .now) -> Viewing? {
        prune(now)
        return entries.last { $0.watched.episodeId == episodeId }?.viewing
    }

    /// The episode was unmarked, or its viewing taken back: the next mark of
    /// it is a new viewing.
    mutating func forget(episodeId: Int64) {
        entries.removeAll { $0.watched.episodeId == episodeId }
    }

    /// A list without the cards that a mark accepted since `moment` has
    /// dealt with.
    mutating func without<Card>(
        since moment: Int,
        _ cards: [Card],
        at now: Date = .now,
        titleId: (Card) -> Int64,
        episodeId: (Card) -> Int64
    ) -> [Card] {
        prune(now)
        let since = entries.filter { $0.order > moment }.map(\.watched)
        if since.isEmpty { return cards }
        return cards.filter { card in
            !since.contains { $0.covers(titleId: titleId(card), episodeId: episodeId(card)) }
        }
    }

    mutating func clear() {
        entries = []
    }

    private mutating func prune(_ now: Date) {
        let oldest = now.addingTimeInterval(-Self.keptFor)
        entries.removeAll { $0.at < oldest }
    }
}
