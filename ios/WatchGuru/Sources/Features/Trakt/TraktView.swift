import AuthenticationServices
import SwiftUI
import WatchGuruAPI

/// Connecting Trakt.
///
/// The authorisation opens in a browser session rather than a web view, so the
/// user can see the address bar says trakt.tv before typing a password there.
/// The session closes itself when Trakt sends the browser back, and the screen
/// still reloads when the app becomes active, in case it was left some other
/// way.
struct TraktView: View {

    @Environment(Session.self) private var session
    @Environment(\.webAuthenticationSession) private var webAuthenticationSession
    @Environment(\.scenePhase) private var scenePhase
    @State private var model: TraktModel?

    var body: some View {
        Group {
            if let model {
                switch model.state {
                case .loading:
                    ProgressView()
                case .failed(let failure):
                    FailureView(failure: failure) { Task { await model.load() } }
                case .content(let status), .refreshing(let status):
                    form(status: status, model: model)
                case .empty:
                    EmptyView()
                }
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Trakt")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            if model == nil {
                let created = TraktModel(client: session.client)
                created.onSyncFinished = { [session] in session.watchRevision += 1 }
                model = created
                await created.load()
            } else if let model {
                // Back on the screen: refresh, and pick up a sync still running.
                await model.load()
            }
        }
        .onChange(of: scenePhase) { _, phase in
            // Back from the browser: what changed happened elsewhere, so the
            // only way to know is to ask.
            if phase == .active, let model, !model.isConnecting {
                Task { await model.load() }
            }
        }
        .alert("Couldn't update Trakt", isPresented: Binding(
            get: { model?.failureMessage != nil },
            set: { if !$0 { model?.failureMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(model?.failureMessage ?? "")
        }
        .onDisappear { model?.stopFollowing() }
        .screenView(.trakt)
    }

    /// Opens Trakt in a browser session and finishes with what it hands back.
    private func connect(model: TraktModel) async {
        // The browser session's permission prompt makes the scene inactive and
        // active again; reloading then would race the completion below and
        // could show "not connected" over a connection that just succeeded.
        model.isConnecting = true
        defer { model.isConnecting = false }

        guard let url = await model.authorizationURL() else { return }
        let callback: URL
        do {
            if #available(iOS 17.4, *) {
                callback = try await webAuthenticationSession.authenticate(
                    using: url,
                    callback: .customScheme(TraktModel.callbackScheme),
                    preferredBrowserSession: .shared,
                    additionalHeaderFields: [:]
                )
            } else {
                callback = try await webAuthenticationSession.authenticate(
                    using: url,
                    callbackURLScheme: TraktModel.callbackScheme,
                    preferredBrowserSession: .shared
                )
            }
        } catch {
            // Closing the sheet or pressing Deny is an answer, not a fault.
            return
        }
        await model.finish(callback: callback)
        if model.firstSyncPending {
            model.firstSyncPending = false
            await model.syncNow()
        }
    }

    private func form(status: TraktStatusResponse, model: TraktModel) -> some View {
        List {
            Section {
                Text(
                    """
                    If you already scrobble to Trakt — from Plex, Kodi, Infuse or \
                    anywhere else — connecting it brings all of that here.
                    """
                )
                .font(.subheadline)
            } footer: {
                Text("You approve it on trakt.tv in your browser; Watch Guru never sees your Trakt password.")
            }

            Section {
                StatusRow(status: status)
                if let result = model.lastSync {
                    LastSyncRow(result: result)
                }
            }

            Section {
                if status.connected {
                    Button {
                        Task { await model.syncNow() }
                    } label: {
                        HStack {
                            Text("Sync now")
                            if status.watchlistSync.running {
                                Spacer()
                                ProgressView()
                                    .accessibilityLabel(Text("Syncing"))
                            }
                        }
                    }
                    .disabled(model.isBusy || status.watchlistSync.running)
                    Button("Disconnect", role: .destructive) {
                        Task { await model.disconnect() }
                    }
                    .disabled(model.isBusy)
                } else {
                    Button("Connect Trakt") {
                        Task { await connect(model: model) }
                    }
                    .disabled(model.isBusy)
                }
            } footer: {
                status.connected
                    ? Text("Syncing also runs by itself every couple of hours.")
                    : Text("This opens trakt.tv. Approve there and you come straight back here.")
            }

            if status.connected {
                WatchlistSyncSection(sync: status.watchlistSync, model: model)
            }

            if !status.recentRuns.isEmpty {
                Section("Recent syncs") {
                    ForEach(status.recentRuns, id: \.id) { run in
                        SyncRunRow(run: run)
                    }
                }
            }

            Section {
                Text(
                    """
                    Watch Guru holds the access Trakt gives it, encrypted, and never your \
                    password. Disconnecting revokes it at Trakt as well as here.
                    """
                )
                .font(.caption)
                .foregroundStyle(.secondary)
            }
        }
    }
}

private struct StatusRow: View {

    let status: TraktStatusResponse

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Label {
                Text(ConnectionActivity.summary(
                    connected: status.connected,
                    account: status.account,
                    waiting: String(localized: "Approve the connection in your browser, then come back here.")))
            } icon: {
                Image(systemName: icon).foregroundStyle(tint)
            }
            if let lastSyncAt = status.account?.lastSyncAt {
                Text("Last synced \(lastSyncAt.formatted(.relative(presentation: .named)))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }

    private var health: ConnectionActivity.Health {
        ConnectionActivity.health(connected: status.connected, account: status.account)
    }

    private var icon: String {
        switch health {
        case .notConnected: "link.badge.plus"
        case .waiting: "clock"
        case .working: "checkmark.circle"
        case .needsAttention: "exclamationmark.triangle"
        }
    }

    private var tint: Color {
        switch health {
        case .needsAttention: .caution
        case .working: .positive
        default: .secondary
        }
    }
}

/// What the sync the user just asked for did.
///
/// Anything unmatched is named rather than counted: "3 items could not be
/// matched" is not something a person can act on, and a title they recognise is.
private struct LastSyncRow: View {

    let result: SyncResultResponse

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("Recorded \(result.imported) viewings.")
            if !result.problems.isEmpty {
                Text("Could not be matched: \(result.problems.joined(separator: ", "))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

/// Two-way Watchlist sync with Trakt (#305): the switch, and what its last
/// run did. Off until the person turns it on, because it writes to their
/// Trakt account.
private struct WatchlistSyncSection: View {

    let sync: WatchlistSyncResponse
    let model: TraktModel

    /// The position the person just chose, shown until the server answers:
    /// turning it on runs the first sync, which can take a few seconds.
    @State private var pending: Bool?

    var body: some View {
        Section {
            Toggle(isOn: Binding(
                get: { pending ?? sync.enabled },
                set: { enabled in
                    pending = enabled
                    Task {
                        await model.setWatchlistSync(enabled)
                        pending = nil
                    }
                }
            )) {
                HStack {
                    Text("Sync Watchlist")
                    if pending == true || (sync.enabled && sync.running) {
                        ProgressView()
                            .accessibilityLabel(Text("Syncing"))
                    }
                }
            }
            .disabled(model.isBusy)

            if sync.enabled, let lastSyncAt = sync.lastSyncAt {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Watchlist synced \(lastSyncAt.formatted(.relative(presentation: .named)))")
                    Group {
                        if sync.addedHere + sync.removedHere + sync.addedThere + sync.removedThere == 0 {
                            Text("Nothing to change")
                        }
                        if sync.addedHere > 0 {
                            Text("Added to your Watchlist: \(sync.addedHere)")
                        }
                        if sync.removedHere > 0 {
                            Text("Taken off your Watchlist: \(sync.removedHere)")
                        }
                        if sync.addedThere > 0 {
                            Text("Added to Trakt: \(sync.addedThere)")
                        }
                        if sync.removedThere > 0 {
                            Text("Taken off Trakt: \(sync.removedThere)")
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
            }

            if sync.enabled, let notice = sync.notice {
                Label {
                    Text(Self.message(for: notice))
                } icon: {
                    if notice == .failed {
                        Image(systemName: "exclamationmark.triangle").foregroundStyle(Color.caution)
                    } else {
                        Image(systemName: "info.circle").foregroundStyle(.secondary)
                    }
                }
                .font(.subheadline)
            }
        } footer: {
            Text(
                """
                Keeps your Watchlist and your Trakt watchlist the same, both ways. Turning it on \
                adds what is missing on each side and removes nothing. Titles you are watching or \
                have watched never go back to your Watchlist.
                """
            )
        }
    }

    static func message(for notice: WatchlistSyncResponse.Notice) -> String {
        switch notice {
        case .removalsHeldBack:
            String(localized: "Most of your Trakt watchlist was gone at once, so nothing was taken off your Watchlist yet. If it is still gone at a later sync, it will be.")
        case .providerListFull:
            String(localized: "Your Trakt watchlist is full, so some titles could not be added there. Nothing was taken off your Watchlist here.")
        case .someUnmatched:
            String(localized: "Some titles on your Trakt watchlist could not be found and were left out.")
        case .failed:
            String(localized: "The last Watchlist sync with Trakt did not work. The next sync tries again.")
        }
    }
}

private struct SyncRunRow: View {

    let run: SyncRunResponse

    var body: some View {
        HStack(alignment: .top) {
            Text(ConnectionActivity.describe(run))
                .font(.subheadline)
            Spacer(minLength: 12)
            Text(run.startedAt.formatted(.relative(presentation: .named)))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }
}
