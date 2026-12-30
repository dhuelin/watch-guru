import SwiftUI
import WatchGuruAPI

/// Which provider a Watchlist sync section speaks of: only the copy differs.
enum WatchlistSyncProvider {
    case trakt
    case plex

    var footer: LocalizedStringKey {
        switch self {
        case .trakt:
            "Keeps your Watchlist and your Trakt watchlist the same, both ways. Turning it on adds what is missing on each side and removes nothing. Titles you are watching or have watched never go back to your Watchlist."
        case .plex:
            "Keeps your Watchlist and your Plex Watchlist the same, both ways. Turning it on adds what is missing on each side and removes nothing. Titles you are watching or have watched never go back to your Watchlist."
        }
    }

    func addedThere(_ count: Int) -> Text {
        switch self {
        case .trakt: Text("Added \(count) titles to Trakt")
        case .plex: Text("Added \(count) titles to Plex")
        }
    }

    func removedThere(_ count: Int) -> Text {
        switch self {
        case .trakt: Text("Took \(count) titles off Trakt")
        case .plex: Text("Took \(count) titles off Plex")
        }
    }

    /// Nil for a notice this build does not know (#438): there is nothing
    /// true to say about it.
    func message(for notice: WatchlistSyncResponse.Notice) -> String? {
        switch (self, notice) {
        case (.trakt, .removalsHeldBack):
            String(localized: "Most of your Trakt watchlist was gone at once, so nothing was taken off your Watchlist yet. If it is still gone at a later sync, it will be.")
        case (.trakt, .providerListFull):
            String(localized: "Your Trakt watchlist is full, so some titles could not be added there. Nothing was taken off your Watchlist here.")
        case (.trakt, .someUnmatched):
            String(localized: "Some titles on your Trakt watchlist could not be found and were left out.")
        case (.trakt, .failed):
            String(localized: "The last Watchlist sync with Trakt did not work. The next sync tries again.")
        case (.plex, .removalsHeldBack):
            String(localized: "Most of your Plex Watchlist was gone at once, so nothing was taken off your Watchlist yet. If it is still gone at a later sync, it will be.")
        case (.plex, .providerListFull):
            String(localized: "Your Plex Watchlist is full, so some titles could not be added there. Nothing was taken off your Watchlist here.")
        case (.plex, .someUnmatched):
            String(localized: "Some titles could not be matched between Plex and Watch Guru and were left out.")
        case (.plex, .failed):
            String(localized: "The last Watchlist sync with Plex did not work. The next sync tries again.")
        case (_, .unknownDefaultOpenApi):
            nil
        }
    }
}

/// Two-way Watchlist sync with a provider (#305 Trakt, #307 Plex): the
/// switch, and what its last run did. Off until the person turns it on,
/// because it writes to their account there.
struct WatchlistSyncSection: View {

    let sync: WatchlistSyncResponse
    let provider: WatchlistSyncProvider
    let isBusy: Bool
    let setEnabled: @MainActor (Bool) async -> Void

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
                        await setEnabled(enabled)
                        pending = nil
                    }
                }
            )) {
                HStack {
                    Text("Sync Watchlist")
                    if pending == true {
                        ProgressView()
                            .accessibilityLabel(Text("Syncing"))
                    }
                }
            }
            .disabled(isBusy)

            if sync.enabled, let lastSyncAt = sync.lastSyncAt {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Watchlist synced \(lastSyncAt.formatted(.relative(presentation: .named)))")
                    Group {
                        if sync.addedHere + sync.removedHere + sync.addedThere + sync.removedThere == 0 {
                            Text("Nothing to change")
                        }
                        if sync.addedHere > 0 {
                            Text("Added \(sync.addedHere) titles to your Watchlist")
                        }
                        if sync.removedHere > 0 {
                            Text("Took \(sync.removedHere) titles off your Watchlist")
                        }
                        if sync.addedThere > 0 {
                            provider.addedThere(sync.addedThere)
                        }
                        if sync.removedThere > 0 {
                            provider.removedThere(sync.removedThere)
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
                }
                .accessibilityElement(children: .combine)
            }

            if sync.enabled, let notice = sync.notice, let words = provider.message(for: notice) {
                Label {
                    Text(words)
                } icon: {
                    if notice == .failed {
                        Image(systemName: "exclamationmark.triangle").foregroundStyle(Color.caution)
                    } else {
                        Image(systemName: "info.circle").foregroundStyle(Color.textSecondary)
                    }
                }
                .font(.subheadline)
            }
        } footer: {
            Text(provider.footer)
        }
    }
}
