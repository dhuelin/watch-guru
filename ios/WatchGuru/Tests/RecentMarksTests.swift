import Foundation
import Testing
@testable import WatchGuru

/// The marks the server took a moment ago (#412).
///
/// The queue says which marks still wait. For a short while after a mark has
/// been accepted the app can still hold, or be about to receive, a list that
/// was made without it, and a tap on what that list offers would be a second
/// viewing.
struct RecentMarksTests {

    private struct Card: Equatable {
        let title: Int64
        let episode: Int64
    }

    private let start = Date(timeIntervalSince1970: 1_800_000_000)
    private let cards = [Card(title: 1, episode: 11), Card(title: 2, episode: 21)]

    private func shown(_ recent: inout RecentMarks, since moment: Int, _ cards: [Card], at now: Date) -> [Card] {
        recent.without(since: moment, cards, at: now, titleId: { $0.title }, episodeId: { $0.episode })
    }

    private func episode(_ episodeId: Int64, of titleId: Int64) -> PendingMutation.Watched {
        PendingMutation.Watched(titleId: titleId, episodeId: episodeId)
    }

    @Test("a list asked for before a mark was accepted does not offer its episode")
    func aListOnItsWay() {
        var recent = RecentMarks()
        let asked = recent.moment

        recent.accepted(episode(11, of: 1), at: start)

        let left = shown(&recent, since: asked, cards, at: start)
        #expect(left == [Card(title: 2, episode: 21)])
    }

    @Test("a list asked for after the mark is the server's word")
    func aListAskedForAfterwards() {
        // The server made it knowing of the mark. If it still names the
        // episode, that is for the server to say.
        var recent = RecentMarks()
        recent.accepted(episode(11, of: 1), at: start)

        let asked = recent.moment

        let left = shown(&recent, since: asked, cards, at: start)
        #expect(left == cards)
    }

    @Test("a list that already moved on keeps its card")
    func aListThatMovedOn() {
        // Made after the mark after all: the series' card offers the next
        // episode, and that one was not marked.
        var recent = RecentMarks()
        let asked = recent.moment
        recent.accepted(episode(11, of: 1), at: start)

        let moved = [Card(title: 1, episode: 12), Card(title: 2, episode: 21)]

        let left = shown(&recent, since: asked, moved, at: start)
        #expect(left == moved)
    }

    @Test("a catch-up or a season hides the series whatever its card offers")
    func aRangeHidesTheSeries() {
        var recent = RecentMarks()
        let asked = recent.moment
        recent.accepted(PendingMutation.Watched(titleId: 1, upTo: 15), at: start)
        recent.accepted(PendingMutation.Watched(titleId: 2), at: start)

        let offered = [Card(title: 1, episode: 12), Card(title: 2, episode: 21), Card(title: 3, episode: 31)]

        let left = shown(&recent, since: asked, offered, at: start)
        #expect(left == [Card(title: 3, episode: 31)])
    }

    @Test("an episode tapped again a moment later is the same viewing")
    func theSameViewing() {
        var recent = RecentMarks()
        let viewing = RecentMarks.Viewing(clientRef: "a", watchedAt: start)
        recent.accepted(episode(11, of: 1), viewing: viewing, at: start)

        let again = recent.viewing(of: 11, at: start.addingTimeInterval(5))
        #expect(again == viewing)
        let other = recent.viewing(of: 12, at: start.addingTimeInterval(5))
        #expect(other == nil)
    }

    @Test("an episode unmarked since is a viewing of its own")
    func unmarkedSince() {
        var recent = RecentMarks()
        recent.accepted(
            episode(11, of: 1), viewing: RecentMarks.Viewing(clientRef: "a", watchedAt: start), at: start)

        recent.forget(episodeId: 11)

        let again = recent.viewing(of: 11, at: start)
        #expect(again == nil)
    }

    @Test("a mark is not remembered for long")
    func notForLong() {
        // After that every list the app can hold was asked for after the
        // mark, and a second mark of the episode is a rewatch, as it should
        // be.
        var recent = RecentMarks()
        let asked = recent.moment
        recent.accepted(
            episode(11, of: 1), viewing: RecentMarks.Viewing(clientRef: "a", watchedAt: start), at: start)

        let later = start.addingTimeInterval(RecentMarks.keptFor + 1)

        let other = recent.viewing(of: 11, at: later)
        #expect(other == nil)
        let left = shown(&recent, since: asked, cards, at: later)
        #expect(left == cards)
    }

    @Test("within its time a mark is still remembered")
    func stillRemembered() {
        var recent = RecentMarks()
        let asked = recent.moment
        let viewing = RecentMarks.Viewing(clientRef: "a", watchedAt: start)
        recent.accepted(episode(11, of: 1), viewing: viewing, at: start)

        let later = start.addingTimeInterval(RecentMarks.keptFor - 1)

        let again = recent.viewing(of: 11, at: later)
        #expect(again == viewing)
        let left = shown(&recent, since: asked, cards, at: later)
        #expect(left == [Card(title: 2, episode: 21)])
    }

    @Test("signing out forgets them all")
    func signingOutForgets() {
        var recent = RecentMarks()
        let asked = recent.moment
        recent.accepted(
            episode(11, of: 1), viewing: RecentMarks.Viewing(clientRef: "a", watchedAt: start), at: start)

        recent.clear()

        let other = recent.viewing(of: 11, at: start)
        #expect(other == nil)
        let left = shown(&recent, since: asked, cards, at: start)
        #expect(left == cards)
    }
}
