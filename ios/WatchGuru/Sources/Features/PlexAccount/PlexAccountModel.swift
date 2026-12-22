import Foundation
import Observation
import WatchGuruAPI

/// Signing in with Plex, so the server's watch history syncs without Plex Pass.
///
/// Plex's sign-in is a PIN the user approves on plex.tv. The browser carries
/// nothing back: once it closes, ``finish()`` asks the server whether the PIN
/// was approved, a few times, because the approval can land a moment after the
/// browser hands control back. The server only finishes the sign-in for the
/// account that started it.
@Observable
@MainActor
final class PlexAccountModel {

    private let client: WatchGuruClient

    var state: ViewState<PlexAccountStatusResponse> = .loading {
        didSet { noticeFinishedSync() }
    }
    /// The run last seen running, until a status shows it ended.
    private var runningId: Int64?
    /// Whether the Watchlist sync was last seen running (#307).
    private var watchlistRunning = false
    var lastSync: SyncResultResponse?
    var isBusy = false
    /// From starting a sign-in until the server has answered for it.
    var isConnecting = false
    var failureMessage: String?
    /// Called when a sync has finished, so screens showing watch history
    /// (Up Next above all) can reload instead of waiting for a pull.
    var onSyncFinished: (() -> Void)?

    /// The sign-in in progress, if any.
    private var pending: PlexAuthorizationResponse?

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
            let status = try await client.plexAccountStatus()
            state = .content(status)
        } catch {
            // A failed refresh keeps the screen it had rather than replacing
            // it with an error.
            if case .refreshing(let current) = state {
                state = .content(current)
            } else {
                state = .failed(error)
            }
        }
    }

    /// The sync under way, if the newest run is still running.
    var running: SyncRunResponse? {
        guard let run = state.value?.recentRuns.first, run.status == .running else { return nil }
        return run
    }

    /// Whether anything is syncing: the history run, or the Watchlist sync
    /// that follows it (#307), which the recent runs do not show.
    var isSyncing: Bool {
        running != nil || state.value?.watchlistSync.running == true
    }

    /// While a sync is running, asks how far it has got every couple of
    /// seconds so the progress bar moves. Returns once the run has ended; the
    /// view runs it in a task tied to the screen, so leaving stops it.
    func followRunningSync() async {
        while isSyncing, !Task.isCancelled {
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled else { return }
            if let status = try? await client.plexAccountStatus() {
                state = .content(status)
            }
        }
    }

    /// Whatever loaded the status (following the run, coming back to the
    /// app, reopening the screen), a run that was running and is not any
    /// more is a finished sync.
    private func noticeFinishedSync() {
        guard case .content(let status) = state else { return }
        let nowRunning = status.recentRuns.first.flatMap { $0.status == .running ? $0.id : nil }
        let nowWatchlist = status.watchlistSync.running
        if (runningId != nil && nowRunning != runningId) || (watchlistRunning && !nowWatchlist) {
            onSyncFinished?()
        }
        runningId = nowRunning
        watchlistRunning = nowWatchlist
    }

    /// - Returns: where to send the user to sign in, or nil if it could not start.
    func start() async -> URL? {
        guard !isBusy else { return nil }
        isBusy = true
        defer { isBusy = false }

        do {
            let authorization = try await client.authorizePlexAccount()
            guard let url = URL(string: authorization.authorizeUrl),
                  Self.isPlexSignInURL(url) else {
                // Whatever the server sent, the app only ever sends the user to
                // Plex: a sign-in page anywhere else is not one to trust.
                failureMessage = String(localized: "Plex cannot be connected from this server right now.")
                return nil
            }
            pending = authorization
            return url
        } catch {
            failureMessage = String(localized: "Plex cannot be connected from this server right now.")
            return nil
        }
    }

    /// Asks whether the sign-in was approved, for up to about ten seconds.
    func finish() async {
        guard let authorization = pending else { return }
        isBusy = true
        defer {
            isBusy = false
            pending = nil
        }

        for attempt in 0..<6 {
            if attempt > 0 {
                try? await Task.sleep(for: .seconds(2))
            }
            do {
                let status = try await client.completePlexAccount(
                    state: authorization.state, pinId: authorization.pinId, code: authorization.code)
                if status.connected {
                    state = .content(status)
                    return
                }
            } catch {
                failureMessage = String(localized: "Plex did not finish connecting. Start again from here.")
                return
            }
        }
        // Not approved: closing the browser without signing in is an answer,
        // not a fault, so nothing is shown.
        await load()
    }

    /// The scheme the server's callback redirects to, which closes the sheet.
    nonisolated static let callbackScheme = "watchguru"

    /// Only an https page on plex.tv is somewhere to sign in to Plex.
    nonisolated static func isPlexSignInURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased() else {
            return false
        }
        return host == "plex.tv" || host.hasSuffix(".plex.tv")
    }

    /// - Parameter full: read the whole history again rather than what is new.
    ///   Only adds what is missing; nothing watched is unmarked.
    func syncNow(full: Bool = false) async {
        guard !isBusy else { return }
        isBusy = true
        defer { isBusy = false }

        do {
            // Hoisted for the region based isolation checker; see TraktModel.
            let result = full
                ? try await client.fullSyncPlexAccount()
                : try await client.syncPlexAccount()
            // A sync carrying on in the background has nothing to report yet;
            // its progress shows on the running run.
            lastSync = result.running == true ? nil : result
            await load()
            // An older server syncs before answering: it is already done.
            if result.running != true { onSyncFinished?() }
        } catch {
            failureMessage = String(localized: "That sync did not work. Try again.")
            UsageAnalytics.log(.errorShown(.sync))
        }
    }

    /// Turns two-way Watchlist sync on or off (#307). Turning it on starts
    /// the first sync on the server, which the screen then follows.
    func setWatchlistSync(_ enabled: Bool) async {
        guard !isBusy else { return }
        isBusy = true
        defer { isBusy = false }

        do {
            // Hoisted for the region based isolation checker; see TraktModel.
            let status = try await client.setPlexWatchlistSync(enabled: enabled)
            state = .content(status)
        } catch {
            // The server may have changed it anyway (a timeout after the
            // fact), so show what it holds now rather than guess.
            failureMessage = String(localized: "Couldn't change Sync Watchlist. Try again.")
            await load()
        }
    }

    func disconnect() async {
        guard !isBusy else { return }
        isBusy = true
        defer { isBusy = false }

        do {
            try await client.disconnectPlexAccount()
            lastSync = nil
            await load()
        } catch {
            failureMessage = String(localized: "That did not work. Try again.")
        }
    }
}
