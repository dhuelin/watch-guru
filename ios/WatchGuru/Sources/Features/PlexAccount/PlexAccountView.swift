import AuthenticationServices
import SwiftUI
import WatchGuruAPI

/// Connecting Plex.
///
/// Signing in is the main way, because it works for everybody: Watch Guru then
/// reads the server's history when the app is opened and once a night. The
/// webhook, which is
/// instant but needs Plex Pass, is offered underneath for those who have it.
struct PlexAccountView: View {

    @Environment(Session.self) private var session
    @Environment(\.webAuthenticationSession) private var webAuthenticationSession
    @Environment(\.scenePhase) private var scenePhase
    @State private var model: PlexAccountModel?
    @State private var confirmingFullSync = false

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
        .navigationTitle("Plex")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            if model == nil {
                let created = PlexAccountModel(client: session.client)
                created.onSyncFinished = { [session] in session.watchRevision += 1 }
                model = created
                await created.load()
            }
        }
        // Restarted whenever a sync starts, and ends with it or with the screen.
        .task(id: model?.isSyncing) {
            await model?.followRunningSync()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active, let model, !model.isConnecting {
                Task { await model.load() }
            }
        }
        .alert("Couldn't update your Plex account", isPresented: Binding(
            get: { model?.failureMessage != nil },
            set: { if !$0 { model?.failureMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(model?.failureMessage ?? "")
        }
        .screenView(.plexAccount)
    }

    /// Opens Plex's sign-in in a browser session, then asks whether it worked.
    private func connect(model: PlexAccountModel) async {
        model.isConnecting = true
        defer { model.isConnecting = false }

        guard let url = await model.start() else { return }
        do {
            if #available(iOS 17.4, *) {
                _ = try await webAuthenticationSession.authenticate(
                    using: url,
                    callback: .customScheme(PlexAccountModel.callbackScheme),
                    preferredBrowserSession: .shared,
                    additionalHeaderFields: [:]
                )
            } else {
                _ = try await webAuthenticationSession.authenticate(
                    using: url,
                    callbackURLScheme: PlexAccountModel.callbackScheme,
                    preferredBrowserSession: .shared
                )
            }
        } catch {
            // Closed by hand: the user may still have approved first, so ask.
        }
        await model.finish()
    }

    private func form(status: PlexAccountStatusResponse, model: PlexAccountModel) -> some View {
        List {
            Section {
                Text("Sign in with Plex and every episode or film you finish on your own Plex server is marked watched here. No Plex Pass needed.")
                    .font(.subheadline)
            } footer: {
                Text("You sign in on plex.tv in your browser; Watch Guru never sees your Plex password.")
            }

            Section {
                PlexStatusRow(status: status)
                if let run = model.running {
                    PlexSyncProgressRow(run: run)
                }
                if model.isConnecting {
                    // The sheet has closed and the app is asking Plex whether
                    // the sign-in was approved, which can take a few seconds.
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Checking with Plex…")
                            .foregroundStyle(Color.textSecondary)
                    }
                }
                if let result = model.lastSync {
                    PlexLastSyncRow(result: result)
                }
            }

            Section {
                if status.connected && !status.signInExpired {
                    Button {
                        Task { await model.syncNow() }
                    } label: {
                        HStack {
                            Text("Sync now")
                            // The history run shows its own progress above;
                            // the Watchlist sync after it has only this.
                            if model.running == nil && status.watchlistSync.running {
                                Spacer()
                                ProgressView()
                                    .accessibilityLabel(Text("Syncing"))
                            }
                        }
                    }
                    .disabled(model.isBusy || model.isSyncing)
                    Button("Full sync") {
                        confirmingFullSync = true
                    }
                    .disabled(model.isBusy || model.isSyncing)
                    .confirmationDialog(
                        "Read your whole Plex history again?",
                        isPresented: $confirmingFullSync,
                        titleVisibility: .visible
                    ) {
                        Button("Full sync") {
                            Task { await model.syncNow(full: true) }
                        }
                    } message: {
                        Text("This can take a few minutes. Anything missing is added and what you have already watched stays as it is.")
                    }
                    Button("Disconnect", role: .destructive) {
                        Task { await model.disconnect() }
                    }
                    .disabled(model.isBusy)
                } else {
                    Button("Sign in with Plex") {
                        Task { await connect(model: model) }
                    }
                    .disabled(model.isBusy)
                    if status.signInExpired {
                        Button("Disconnect", role: .destructive) {
                            Task { await model.disconnect() }
                        }
                        .disabled(model.isBusy)
                    }
                }
            } footer: {
                Text(status.connected
                    ? "Syncs by itself when you open the app and once a night. Nothing you have watched is ever unmarked by a sync."
                    : "Remote Access must be on in your Plex server's settings, so Watch Guru can reach it.")
            }

            if status.connected && !status.signInExpired {
                WatchlistSyncSection(sync: status.watchlistSync, provider: .plex, isBusy: model.isBusy) { enabled in
                    await model.setWatchlistSync(enabled)
                }
            }

            if !status.recentRuns.isEmpty {
                Section("Recent syncs") {
                    ForEach(status.recentRuns, id: \.id) { run in
                        PlexSyncRunRow(run: run)
                    }
                }
            }

            Section {
                NavigationLink("Use a webhook instead") {
                    MediaServerView(service: "plex")
                }
            } footer: {
                Text("With Plex Pass, your server can tell Watch Guru the moment you finish something, and Watch Guru holds no Plex sign-in at all.")
            }

            Section {
                Text("Watch Guru keeps the access Plex gives it encrypted, reads only your own viewing history, and never your password. Disconnecting signs it out at Plex as well as here.")
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
            }
        }
    }
}

private struct PlexStatusRow: View {

    let status: PlexAccountStatusResponse

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Label {
                Text(ConnectionActivity.summary(
                    connected: status.connected,
                    account: status.account,
                    waiting: String(localized: "Signed in. Your history arrives with the first sync.")))
            } icon: {
                Image(systemName: icon).foregroundStyle(tint)
            }
            if status.connected, let name = status.account?.accountLabel {
                Text("Signed in as \(name)")
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
            }
            if let lastSyncAt = status.account?.lastSyncAt {
                Text("Last synced \(lastSyncAt.formatted(.relative(presentation: .named)))")
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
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
        default: .textSecondary
        }
    }
}

/// A sync under way: how much of the history it has read, and what it has
/// recorded so far. Indeterminate until the server knows how much there is.
private struct PlexSyncProgressRow: View {

    let run: SyncRunResponse

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Syncing your Plex history…")
                .font(.subheadline)
            if let total = run.itemsTotal, total > 0 {
                let done = min(run.itemsProcessed ?? 0, total)
                ProgressView(value: Double(done), total: Double(total))
                    .animation(.default, value: done)
                Text("Read \(done) of \(total) viewings, \(run.itemsImported) recorded so far")
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
                    .monospacedDigit()
            } else {
                ProgressView()
                    .progressViewStyle(.linear)
                Text("Recorded \(run.itemsImported) viewings.")
            }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
    }
}

private struct PlexLastSyncRow: View {

    let result: SyncResultResponse

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("Recorded \(result.imported) viewings.")
            if !result.problems.isEmpty {
                Text("Could not be matched: \(result.problems.joined(separator: ", "))")
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
            }
        }
    }
}

private struct PlexSyncRunRow: View {

    let run: SyncRunResponse

    var body: some View {
        HStack(alignment: .top) {
            Text(ConnectionActivity.describe(run))
                .font(.subheadline)
            Spacer(minLength: 12)
            Text(run.startedAt.formatted(.relative(presentation: .named)))
                .font(.caption)
                .foregroundStyle(Color.textSecondary)
        }
    }
}
