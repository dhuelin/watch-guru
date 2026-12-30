import Foundation
import Observation

/// Links into the app: `watchguru://titles/{id}`, optionally followed by
/// `/episodes/{id}` (#225, #226), `watchguru://lists/shared/{token}`, a
/// list somebody shared (#295), also as its web address
/// `https://watchguru.moonwiselabs.com/l/{token}` (a Universal Link, #256),
/// `https://watchguru.moonwiselabs.com/t/{movie|tv}/{TMDB number}`, a title
/// somebody shared (#466),
/// `watchguru://profiles/{handle}`, a Friends profile, from its page on the
/// web (#428), and `watchguru://coming-up`, the release calendar on Home, from the
/// Coming up widget (#281).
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
    /// A shared list waiting to be shown, cleared by whoever shows it.
    var pendingSharedList: SharedListLink?
    /// A title somebody shared, by TMDB's number, cleared by Search when it
    /// goes back from it.
    var pendingSharedTitle: ProviderTitle?
    /// The handle of a Friends profile waiting to be shown, cleared by Friends
    /// when it shows it.
    var pendingProfile: String?
    /// Coming up waiting to be shown, cleared by Home when it shows it.
    var pendingComingUp = false

    private init() {}

    /// Whether a URL is one of ours. True even if its title id is malformed,
    /// so the caller does not hand it to another handler.
    nonisolated static func isOurs(_ url: URL) -> Bool {
        url.scheme == "watchguru" || isSharedListPage(url) || isTitlePage(url)
    }

    /// The web host of shared lists and titles, whose `/l/` and `/t/` pages iOS hands to the app.
    nonisolated static let webHost = "watchguru.moonwiselabs.com"

    /// Whether a URL is a shared list's web page, `https://…/l/{token}`.
    nonisolated static func isSharedListPage(_ url: URL) -> Bool {
        url.scheme == "https" && url.host()?.lowercased() == webHost && url.path().hasPrefix("/l/")
    }

    /// Whether a URL is a title's web page, `https://…/t/{movie|tv}/{number}`.
    nonisolated static func isTitlePage(_ url: URL) -> Bool {
        url.scheme == "https" && url.host()?.lowercased() == webHost && url.path().hasPrefix("/t/")
    }

    /// Queues the title a link points to. - Returns: whether it was understood.
    @discardableResult
    func open(_ url: URL) -> Bool {
        if Self.isComingUp(url) {
            pendingComingUp = true
            return true
        }
        if let token = Self.sharedListToken(in: url) {
            pendingSharedList = SharedListLink(token: token)
            return true
        }
        if let title = Self.sharedTitle(in: url) {
            pendingSharedTitle = title
            return true
        }
        if let handle = Self.profileHandle(in: url) {
            pendingProfile = handle
            return true
        }
        guard let id = Self.titleId(in: url) else { return false }
        pendingTitleId = id
        return true
    }

    /// The token in `watchguru://lists/shared/{token}` or
    /// `https://watchguru.moonwiselabs.com/l/{token}`, or nil. Tokens are
    /// URL-safe Base64, so anything else is not one.
    nonisolated static func sharedListToken(in url: URL) -> String? {
        let parts = url.pathComponents.filter { $0 != "/" }
        let token: String
        if isSharedListPage(url) {
            guard parts.count == 2, parts[0] == "l" else { return nil }
            token = parts[1]
        } else {
            guard url.scheme == "watchguru", url.host() == "lists",
                  parts.count == 2, parts[0] == "shared" else { return nil }
            token = parts[1]
        }
        let allowed = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
        guard (16...64).contains(token.count), token.allSatisfy(allowed.contains) else { return nil }
        return token
    }

    /// The web address that hands a shared list over to the app (website/).
    nonisolated static func sharedListURL(token: String) -> URL? {
        URL(string: "https://\(webHost)/l/" + token)
    }

    /// The title in `https://watchguru.moonwiselabs.com/t/{movie|tv}/{number}`,
    /// or nil. TMDB's number, not one of ours.
    nonisolated static func sharedTitle(in url: URL) -> ProviderTitle? {
        guard isTitlePage(url) else { return nil }
        let parts = url.pathComponents.filter { $0 != "/" }
        guard parts.count == 3, let number = Int64(parts[2]), number > 0 else { return nil }
        switch parts[1] {
        case "movie": return ProviderTitle(providerId: number, titleType: .movie)
        case "tv": return ProviderTitle(providerId: number, titleType: .tvSeries)
        default: return nil
        }
    }

    /// The page a title is shared as (website/, #466). Android builds the same
    /// address in TitleSharing.kt.
    nonisolated static func titleURL(isSeries: Bool, providerId: Int64) -> URL? {
        URL(string: "https://\(webHost)/t/\(isSeries ? "tv" : "movie")/\(providerId)")
    }

    /// The handle in `watchguru://profiles/{handle}`, or nil: letters, digits
    /// and underscores, 3 to 30, as the server gives them out.
    nonisolated static func profileHandle(in url: URL) -> String? {
        guard url.scheme == "watchguru", url.host() == "profiles" else { return nil }
        let parts = url.pathComponents.filter { $0 != "/" }
        guard parts.count == 1, let handle = parts.first,
              handle.wholeMatch(of: #/[A-Za-z0-9_]{3,30}/#) != nil else { return nil }
        return handle
    }

    /// Whether a URL is `watchguru://coming-up`.
    nonisolated static func isComingUp(_ url: URL) -> Bool {
        isOurs(url) && url.host() == "coming-up"
    }

    /// The title id in `watchguru://titles/{id}[/episodes/{id}]`, or nil.
    nonisolated static func titleId(in url: URL) -> Int64? {
        guard isOurs(url), url.host() == "titles" else { return nil }
        let parts = url.pathComponents.filter { $0 != "/" }
        guard let first = parts.first else { return nil }
        return Int64(first)
    }
}

/// A shared list to open, as a sheet item.
struct SharedListLink: Identifiable, Hashable {
    let token: String
    var id: String { token }
}
