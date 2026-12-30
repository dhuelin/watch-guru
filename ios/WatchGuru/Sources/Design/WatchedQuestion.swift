import SwiftUI
import WatchGuruAPI

/// What to ask before "Watched" is set on titles (#415).
///
/// For a series the status ticks every aired episode with it (#168), and with
/// that the place somebody had reached is gone. So it is asked when more than
/// one episode would be ticked; a film, a finished series and the last
/// episode of one go without a question.
struct WatchedQuestion: Equatable, Sendable {

    /// How many titles change.
    let titles: Int
    /// The title, when it is one.
    let name: String?
    /// How many episodes are ticked, or nil where the screen does not know.
    let episodes: Int?

    /// For titles in the Library, which knows how far each series is. Nil
    /// when nothing needs asking.
    static func about(_ items: [WatchlistItemResponse]) -> WatchedQuestion? {
        let changing = items.filter { $0.status != .completed }
        let episodes = changing
            .filter { $0.title.titleType == .tvSeries }
            .compactMap(\.progress)
            .reduce(0) { $0 + max($1.airedEpisodes - $1.watchedEpisodes, 0) }
        guard episodes > 1 else { return nil }
        return WatchedQuestion(
            titles: changing.count,
            name: changing.count == 1 ? changing.first?.title.primaryTitle : nil,
            episodes: episodes)
    }

    /// For search results, which say what is in the library but not how far:
    /// asked when a series among them is under way.
    ///
    /// - Parameter status: what a result is known to be, from the server or
    ///   set here since.
    static func about(_ hits: [SearchHit], status: (SearchHit) -> String?) -> WatchedQuestion? {
        let changing = hits.filter { status($0) != LibraryEntry.Status.completed.rawValue }
        // One this build does not know may well be (#438): better asked.
        let underWay = [LibraryEntry.Status.watching, .onHold, .dropped, .unknownDefaultOpenApi].map(\.rawValue)
        guard changing.contains(where: { hit in
            hit.titleType == .tvSeries && status(hit).map(underWay.contains) == true
        }) else { return nil }
        return WatchedQuestion(
            titles: changing.count,
            name: changing.count == 1 ? changing.first?.title : nil,
            episodes: nil)
    }

    var title: String {
        guard let name else { return String(localized: "Mark \(titles) titles watched?") }
        guard let episodes else { return String(localized: "Mark all episodes of \(name) watched?") }
        return String(localized: "Mark \(episodes) episodes of \(name) watched?")
    }

    /// Nil when the title says it all.
    var message: String? {
        guard name == nil else { return nil }
        guard let episodes else { return String(localized: "For a series, that is every episode aired so far.") }
        return String(localized: "Including \(episodes) episodes you have not marked yet.")
    }
}

/// A question on screen, and what is done when it is answered with yes.
struct WatchedRequest: Sendable {
    let question: WatchedQuestion
    let confirmed: @MainActor () -> Void
}

extension View {

    /// Asks before "Watched" ticks the episodes of a series (#415).
    func asksBeforeWatched(_ request: Binding<WatchedRequest?>) -> some View {
        confirmationDialog(
            request.wrappedValue?.question.title ?? "",
            isPresented: Binding(
                get: { request.wrappedValue != nil },
                set: { if !$0 { request.wrappedValue = nil } }
            ),
            titleVisibility: .visible,
            presenting: request.wrappedValue
        ) { asked in
            Button("Mark watched") { asked.confirmed() }
            Button("Cancel", role: .cancel) {}
        } message: { asked in
            if let message = asked.question.message { Text(verbatim: message) }
        }
    }
}
