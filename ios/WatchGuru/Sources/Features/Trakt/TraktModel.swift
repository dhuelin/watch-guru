import Foundation
import Observation
import WatchGuruAPI

/// Connecting Trakt.
///
/// Authorising happens in a browser session. Trakt sends the browser to the
/// backend's callback, which redirects to ``callbackScheme``; the session closes
/// on that and hands the URL back here, and ``finish(callback:)`` completes the
/// flow with this app's own session. The server will only connect Trakt for the
/// account that started the flow, so an authorisation link forwarded to someone
/// else connects nothing.
@Observable
@MainActor
final class TraktModel {

    private let client: WatchGuruClient

    var state: ViewState<TraktStatusResponse> = .loading
    /// What the sync the user just asked for did, until they leave.
    var lastSync: SyncResultResponse?
    var isBusy = false
    /// From asking for an authorisation URL until the browser hands back.
    var isConnecting = false
    var failureMessage: String?
    /// Called when a sync has finished, so screens showing watch history
    /// (Up Next above all) can reload instead of waiting for a pull.
    var onSyncFinished: (() -> Void)?

    init(client: WatchGuruClient) {
        self.client = client
    }

    func load() async {
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }
        do {
            let status = try await client.traktStatus()
            state = .content(status)
            followIfRunning()
        } catch {
            state = .failed(error)
        }
    }

    /// Starts following a sync the server says is running, unless already
    /// following one: back on the screen mid-sync, the spinner must still end.
    private func followIfRunning() {
        guard followTask == nil, state.value?.watchlistSync.running == true else { return }
        followTask = Task { await self.followWatchlistSync() }
    }

    /// - Returns: where to send the user to approve, or nil if it could not start.
    func authorizationURL() async -> URL? {
        guard !isBusy else { return nil }
        isBusy = true
        defer { isBusy = false }

        do {
            let authorization = try await client.authorizeTrakt()
            guard let url = URL(string: authorization.authorizeUrl),
                  Self.isTraktAuthorizationURL(url) else {
                // Whatever the server sent, the app only ever sends the user
                // to Trakt: a sign-in page anywhere else is not one to trust.
                failureMessage = String(localized: "Trakt cannot be connected from this server right now.")
                return nil
            }
            return url
        } catch {
            // A 409 here is the honest case: this server has no Trakt
            // application configured, and retrying changes nothing.
            failureMessage = String(localized: "Trakt cannot be connected from this server right now.")
            return nil
        }
    }

    /// The scheme the backend's callback redirects to. The browser session
    /// watches for it; nothing else in the app registers it.
    nonisolated static let callbackScheme = "watchguru"

    /// Completes an authorisation from the URL the browser session returned.
    func finish(callback: URL) async {
        guard let parameters = Self.callbackParameters(callback) else {
            failureMessage = String(localized: "Trakt did not finish connecting. Try again.")
            return
        }
        isBusy = true
        defer { isBusy = false }

        do {
            // Hoisted for the region based isolation checker; see syncNow.
            let status = try await client.completeTrakt(code: parameters.code, state: parameters.state)
            state = .content(status)
            firstSyncPending = status.account?.lastSyncAt == nil
        } catch {
            failureMessage = String(localized: "Trakt did not finish connecting. Start again from here.")
            return
        }
    }

    /// Set when a new connection has never synced. The view then syncs at
    /// once rather than leaving it to the next scheduled run (#254): somebody
    /// connecting during setup is about to be asked about titles, and should
    /// not be asked about ones they already logged on Trakt.
    var firstSyncPending = false

    /// The code and state from `watchguru://trakt/callback?code=…&state=…`, or
    /// nil for anything else.
    nonisolated static func callbackParameters(_ url: URL) -> (code: String, state: String)? {
        guard url.scheme?.lowercased() == callbackScheme,
              url.host?.lowercased() == "trakt",
              url.path == "/callback",
              let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
              let code = items.first(where: { $0.name == "code" })?.value, !code.isEmpty,
              let state = items.first(where: { $0.name == "state" })?.value, !state.isEmpty
        else {
            return nil
        }
        return (code, state)
    }

    /// Only an https page on trakt.tv is somewhere to send the user to approve.
    nonisolated static func isTraktAuthorizationURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased() else {
            return false
        }
        return host == "trakt.tv" || host.hasSuffix(".trakt.tv")
    }

    func syncNow() async {
        guard !isBusy else { return }
        isBusy = true
        let before = state.value?.account?.lastSyncAt
        defer { isBusy = false }

        do {
            // Hoisted, as everywhere else here: an await inlined into an
            // assignment the region based isolation checker cannot follow is
            // what broke the iOS build last time. TitleDetailModel has the
            // long version of this note.
            let result = try await client.syncTrakt()
            if result.running == true {
                // A sync was already going (the switch's first one, say):
                // follow that instead of reporting counts it has not made.
                await load()
                // Already over by now (a quick one): nothing will follow it,
                // so let the library reload here.
                if followTask == nil { onSyncFinished?() }
                return
            }
            lastSync = result
            onSyncFinished?()
            await load()
        } catch {
            // No answer in time is not a failed sync: the first one can take
            // longer than a request waits (#439). While the server says it is
            // at it, that is followed.
            if case .offline = error, let status = try? await client.traktStatus() {
                state = .content(status)
                followIfRunning()
                if followTask != nil { return }
                // Or over by the time it was asked.
                if status.account?.lastSyncAt != before {
                    onSyncFinished?()
                    return
                }
            }
            failureMessage = String(localized: "That sync did not work. Try again.")
            UsageAnalytics.log(.errorShown(.sync))
        }
    }

    /// Turns two-way Watchlist sync on or off (#305). Turning it on starts
    /// the first sync on the server in the background; this follows it until
    /// it has run, then lets the library reload.
    func setWatchlistSync(_ enabled: Bool) async {
        guard !isBusy else { return }
        isBusy = true
        defer { isBusy = false }

        do {
            // Hoisted for the region based isolation checker; see syncNow.
            let status = try await client.setTraktWatchlistSync(enabled: enabled)
            state = .content(status)
        } catch {
            // The server may have changed it anyway (a timeout after the
            // fact), so show what it holds now rather than guess.
            failureMessage = String(localized: "Couldn't change Sync Watchlist. Try again.")
            await load()
            return
        }
        if enabled {
            // Not awaited: the switch is usable again while the first sync runs.
            followIfRunning()
        }
    }

    /// Follows a running sync, set off by the switch.
    private var followTask: Task<Void, Never>?

    /// Stops following, for a screen that has gone.
    func stopFollowing() {
        followTask?.cancel()
        followTask = nil
    }

    /// Looks every two seconds (every fifteen after five minutes, for a long
    /// first sync) until the server says no sync is running, then lets the
    /// library reload. Any Trakt sync counts, with the switch on or off: Sync
    /// now waits for it. A failed look is skipped rather than shown: the
    /// screen already says what it knows. Leaving the screen stops it.
    private func followWatchlistSync() async {
        var looks = 0
        while state.value?.watchlistSync.running == true {
            looks += 1
            try? await Task.sleep(for: .seconds(looks <= 150 ? 2 : 15))
            if Task.isCancelled { return }
            if let status = try? await client.traktStatus() {
                state = .content(status)
            }
        }
        if Task.isCancelled { return }
        followTask = nil
        onSyncFinished?()
    }

    func disconnect() async {
        guard !isBusy else { return }
        isBusy = true
        defer { isBusy = false }

        do {
            try await client.disconnectTrakt()
            lastSync = nil
            await load()
        } catch {
            failureMessage = String(localized: "That did not work. Try again.")
        }
    }
}
