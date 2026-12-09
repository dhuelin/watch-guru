import SwiftUI
import WatchGuruAPI

/// People the viewer follows who watched this title, as a row of avatars.
///
/// Social proof the way the big apps show it: faces first, then how much
/// each person watched and when. Tapping a person opens their profile.
struct FriendsWatchedSection: View {
    let found: TitleWatchersResponse
    let open: (String) -> Void

    private var watchers: [TitleWatcherResponse] { found.watchers }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Friends who watched").font(.title3.bold())
                .accessibilityAddTraits(.isHeader)
            Text(summary).font(.subheadline).foregroundStyle(.secondary)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(watchers, id: \.handle) { watcher in
                        Button { open(watcher.handle) } label: { person(watcher) }
                            .buttonStyle(.plain)
                            .accessibilityHint(Text("Opens their profile"))
                    }
                }
                .padding(.horizontal, 1)
            }
            .scrollClipDisabled()
        }
    }

    private func person(_ watcher: TitleWatcherResponse) -> some View {
        VStack(spacing: 6) {
            Avatar(name: watcher.name, handle: watcher.handle, size: 56)
            Text(verbatim: watcher.name)
                .font(.footnote.weight(.semibold))
                .lineLimit(1)
            Text(verbatim: detail(watcher))
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(2)
                .multilineTextAlignment(.center)
        }
        .frame(width: 84)
        .accessibilityElement(children: .combine)
    }

    /// "Anna watched", "Anna and Ben watched", "Anna and 3 others watched".
    /// From the total, not the list: the server names only the most recent few.
    private var summary: String {
        guard let first = watchers.first?.name else { return "" }
        let total = max(found.total, watchers.count)
        if total == 1 { return String(localized: "\(first) watched this") }
        if total == 2, watchers.count >= 2 { return String(localized: "\(first) and \(watchers[1].name) watched this") }
        return String(localized: "\(first) and \(total - 1) others watched this")
    }

    private func detail(_ watcher: TitleWatcherResponse) -> String {
        let when = watcher.lastWatchedAt.formatted(.relative(presentation: .named))
        switch watcher.episodes {
        case 0: return when
        case 1: return String(localized: "1 episode") + " · " + when
        default: return String(localized: "\(watcher.episodes) episodes") + " · " + when
        }
    }
}
