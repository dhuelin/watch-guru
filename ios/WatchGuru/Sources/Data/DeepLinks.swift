import Foundation
import Observation

/// Links into the app: `watchguru://titles/{id}`, optionally followed by
/// `/episodes/{id}` (#225, #226).
///
/// Opened from three places that cannot share an owner: a tapped notification
/// (on the app delegate, which UIKit constructs), the widget and any other URL
/// (`onOpenURL`). Hence a shared box, like `PushTokens`. Home watches it and
/// shows the title; the episode part is accepted and not used yet, since the
/// title screen already offers the next episode.
@MainActor
@Observable
final class DeepLinks {

    static let shared = DeepLinks()

    /// A title waiting to be shown, cleared by whoever shows it.
    var pendingTitleId: Int64?

    private init() {}

    /// Whether a URL is one of ours. True even if its title id is malformed,
    /// so the caller does not hand it to another handler.
    nonisolated static func isOurs(_ url: URL) -> Bool {
        url.scheme == "watchguru"
    }

    /// Queues the title a link points to. - Returns: whether it was understood.
    @discardableResult
    func open(_ url: URL) -> Bool {
        guard let id = Self.titleId(in: url) else { return false }
        pendingTitleId = id
        return true
    }

    /// The title id in `watchguru://titles/{id}[/episodes/{id}]`, or nil.
    nonisolated static func titleId(in url: URL) -> Int64? {
        guard isOurs(url), url.host() == "titles" else { return nil }
        let parts = url.pathComponents.filter { $0 != "/" }
        guard let first = parts.first else { return nil }
        return Int64(first)
    }
}
