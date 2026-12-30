import AppTrackingTransparency
import SwiftUI
import WatchGuruAPI

/// Settings → Diagnostics (#323): why something does not work on this
/// device, without a debugger. Always in Settings in debug and TestFlight
/// builds; in App Store builds after tapping the version seven times.
struct DiagnosticsView: View {

    let user: UserResponse

    @Environment(Session.self) private var session
    @Environment(AdsConsent.self) private var ads
    @Environment(\.openURL) private var openURL
    @State private var groups: [Diagnostics.Group] = []
    @State private var requests: [APILog.Entry] = []
    @State private var copied = false
    @State private var noMailApp = false
    @State private var confirmingCrash = false
    @AppStorage(Diagnostics.unlockedKey) private var unlocked = false
    @State private var cleared = false
    @State private var reset = false

    private var offersCrash: Bool {
        switch Diagnostics.Channel.current {
        case .debug: true
        case .testFlight: unlocked
        case .appStore: false
        }
    }

    var body: some View {
        List {
            // A first load: rows shaped like the facts, not a spinner (#333).
            if groups.isEmpty {
                Section {
                    ForEach(0..<6, id: \.self) { _ in
                        LabeledContent {
                            Text(verbatim: Diagnostics.versionAndBuild)
                        } label: {
                            Text("Version")
                        }
                    }
                }
                .redacted(reason: .placeholder)
                .skeletonPulse()
            }
            ForEach(groups) { group in
                Section {
                    ForEach(group.rows) { row in
                        LabeledContent {
                            Text(verbatim: row.displayValue)
                                .textSelection(.enabled)
                        } label: {
                            Text(row.title)
                        }
                    }
                } header: {
                    Text(group.title)
                }
            }
            Section {
                if requests.isEmpty {
                    Text("No requests yet")
                        .foregroundStyle(Color.textSecondary)
                }
                ForEach(Array(requests.enumerated()), id: \.offset) { _, entry in
                    RequestRow(entry: entry)
                }
            } header: {
                Text("Recent requests")
            } footer: {
                Text("This device's last 50 requests to the server: method, path, answer and time. Kept until the app quits.")
            }
            Section {
                Button("Copy report") {
                    UIPasteboard.general.string = report
                    copied = true
                }
                Button("Send to support") { sendToSupport() }
            } footer: {
                Text("The report holds your account number and this device's settings, never your sign-in or what you watch.")
            }
            Section {
                Button("Clear cached images") {
                    URLCache.shared.removeAllCachedResponses()
                    ImageLoader.shared.clear()
                    cleared = true
                }
                Button("Show tips and prompts again") {
                    Diagnostics.resetTipsAndPrompts()
                    reset = true
                }
                // On TestFlight only after the seven taps: App Review looks at
                // an install that cannot be told from one (#481).
                if offersCrash {
                    Button("Test a crash", role: .destructive) { confirmingCrash = true }
                }
            }
        }
        .screenBackground()
        .navigationTitle("Diagnostics")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
        .alert("Report copied", isPresented: $copied) {
            Button("OK", role: .cancel) {}
        }
        .alert("Cached images cleared", isPresented: $cleared) {
            Button("OK", role: .cancel) {}
        }
        .alert("Tips and prompts reset", isPresented: $reset) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Tips show again after Watch Guru restarts.")
        }
        .alert("No mail app", isPresented: $noMailApp) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("The report has been copied. Paste it into a message to support@moonwiselabs.com.")
        }
        .confirmationDialog("Crash Watch Guru now?", isPresented: $confirmingCrash, titleVisibility: .visible) {
            Button("Crash", role: .destructive) {
                fatalError("Diagnostics test crash")
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The report reaches Crashlytics the next time the app starts.")
        }
    }

    private var report: String {
        Diagnostics.report(groups: groups, requests: requests)
    }

    private func sendToSupport() {
        let body = report
        guard let url = Diagnostics.mail(subject: String(localized: "Watch Guru diagnostics"), body: body) else { return }
        openURL(url) { accepted in
            if !accepted {
                UIPasteboard.general.string = body
                noMailApp = true
            }
        }
    }

    private func load() async {
        requests = APILog.shared.recent()
        async let server = serverGroup()
        async let connections = connectionsGroup()
        let privacy = await privacyGroup()
        groups = [appGroup(), await server, accountGroup(), privacy, await connections]
    }

    private func appGroup() -> Diagnostics.Group {
        Diagnostics.Group(title: "App", rows: [
            .init("Version", Diagnostics.versionAndBuild),
            .init("Channel", Diagnostics.Channel.current.name),
            .init("System", Diagnostics.systemVersion),
            .init("Device", Diagnostics.deviceModel),
            .init("Language", Locale.preferredLanguages.first ?? "?"),
            .init("Phone region", Locale.current.region?.identifier ?? "?"),
            .init("Time zone", TimeZone.current.identifier),
        ])
    }

    private func serverGroup() async -> Diagnostics.Group {
        let base = Session.defaultBaseURL
        let (reachable, milliseconds) = await Diagnostics.ping(base)
        return Diagnostics.Group(title: "Server", rows: [
            .init("Address", base.host() ?? base.absoluteString),
            .init("Reachable", reachable),
            .init("Response time", Diagnostics.duration(milliseconds)),
        ])
    }

    private func accountGroup() -> Diagnostics.Group {
        var rows: [Diagnostics.Row] = [
            .init("Account number", String(user.id)),
            .init("Account region", user.region),
            .init("Account time zone", user.timeZone),
        ]
        if let tokens = session.tokens.tokens() {
            rows.append(.init("Session renews", Diagnostics.timestamp(tokens.accessTokenExpiresAt)))
        }
        return Diagnostics.Group(title: "Account", rows: rows)
    }

    private func privacyGroup() async -> Diagnostics.Group {
        let notifications: LocalizedStringResource = switch await PushTokens.shared.permission() {
        case .allowed: "Allowed"
        case .denied: "Not allowed"
        case .notAsked: "Not asked"
        }
        var rows: [Diagnostics.Row] = [
            .init("Notifications", word: notifications),
            .init("Push token", PushTokens.shared.token != nil),
        ]
        if let failure = PushTokens.shared.failure {
            rows.append(.init("Push token error", failure))
        }
        let tracking: LocalizedStringResource = switch ATTrackingManager.trackingAuthorizationStatus {
        case .authorized: "Allowed"
        case .denied, .restricted: "Not allowed"
        case .notDetermined: "Not asked"
        @unknown default: "Unknown"
        }
        rows += [
            // The backend's switch (#214), as last read: off explains "no
            // banner" before consent or fill do.
            .init("Ads switched on", session.update.adsEnabled),
            .init("Ads allowed", ads.canShowAds),
            .init("Ad privacy settings", ads.privacyOptionsRequired),
            .init("Tracking", word: tracking),
            .init("Usage statistics", UsageAnalytics.isCollecting),
            .init("Crash reports", CrashReporting.isEnabled),
        ]
        return Diagnostics.Group(title: "Permissions and privacy", rows: rows)
    }

    /// Every connection and its last sync, fetched side by side.
    private func connectionsGroup() async -> Diagnostics.Group {
        let client = session.client
        async let plexAccount = try? client.plexAccountStatus()
        async let plex = try? client.mediaServerStatus(service: "plex") // not copy
        async let jellyfin = try? client.mediaServerStatus(service: "jellyfin") // not copy
        async let emby = try? client.mediaServerStatus(service: "emby") // not copy
        async let trakt = try? client.traktStatus()

        var rows: [Diagnostics.Row] = []
        func add(_ name: String, connected: Bool?, runs: [SyncRunResponse]?) {
            guard let connected else {
                rows.append(.init(LocalizedStringResource(stringLiteral: name), word: "Unknown"))
                return
            }
            guard connected else { return }
            rows.append(.init(LocalizedStringResource(stringLiteral: name), Diagnostics.lastRun(runs ?? [])))
        }
        let (a, p, j, e, t) = await (plexAccount, plex, jellyfin, emby, trakt)
        add("Plex account", connected: a?.connected, runs: a?.recentRuns) // not copy
        add("Plex webhook", connected: p?.connected, runs: p?.recentRuns) // not copy
        add("Jellyfin", connected: j?.connected, runs: j?.recentRuns) // not copy
        add("Emby", connected: e?.connected, runs: e?.recentRuns) // not copy
        add("Trakt", connected: t?.connected, runs: t?.recentRuns) // not copy
        if rows.isEmpty {
            rows.append(.init("Connected", word: "None"))
        }
        return Diagnostics.Group(title: "Connections", rows: rows)
    }
}

/// One request: what was asked, and how it went.
private struct RequestRow: View {
    let entry: APILog.Entry

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: "\(entry.method) \(entry.path)")
                .font(.footnote.monospaced())
                .lineLimit(2)
            HStack {
                Text(verbatim: Diagnostics.time(entry.date))
                Text(verbatim: entry.status.map(String.init) ?? "–")
                    .foregroundStyle(entry.status.map { $0 < 400 } ?? false ? Color.textSecondary : Color.negative)
                Text(verbatim: Diagnostics.duration(entry.milliseconds))
            }
            .font(.caption.monospacedDigit())
            .foregroundStyle(Color.textSecondary)
        }
        .textSelection(.enabled)
        .accessibilityElement(children: .combine)
    }
}
