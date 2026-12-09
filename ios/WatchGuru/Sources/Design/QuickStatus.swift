import SwiftUI
import WatchGuruAPI

/// The two statuses a title can be given without opening it (#159): from a
/// long press on one title, or from the bar under a selection of many.
///
/// "Watched" is the Completed status, the same thing the taste deck's "seen"
/// sets. It does not tick a series' episodes, as choosing Completed on the
/// title screen does not.
enum QuickStatus: String, CaseIterable, Identifiable, Sendable {
    case watched = "COMPLETED"  // not copy
    case watchlist = "WATCHLIST"  // not copy

    var id: Self { self }

    /// The verb on a menu item, for a title that is not in this state yet.
    var action: LocalizedStringKey {
        switch self {
        case .watched: "Mark as watched"
        case .watchlist: "Add to watchlist"
        }
    }

    /// The short word on the selection bar, and on a menu item for the state
    /// the title is already in.
    var label: LocalizedStringKey {
        switch self {
        case .watched: "Watched"
        case .watchlist: "Watchlist"
        }
    }

    var symbol: String {
        switch self {
        case .watched: "checkmark.circle"
        case .watchlist: "bookmark"
        }
    }

    // The generated client has one status enum per model, all with the same
    // raw values, so each conversion is by raw value and cannot fail.
    var itemStatus: WatchlistItemResponse.Status { .init(rawValue: rawValue)! }
    var updateStatus: UpdateWatchlistItem.Status { .init(rawValue: rawValue)! }
    var addStatus: AddToWatchlist.Status { .init(rawValue: rawValue)! }

    /// Which of the two a stored status is, if either. Watching, on hold and
    /// dropped are neither, so the menu offers both.
    init?(raw: String?) {
        guard let raw, let status = QuickStatus(rawValue: raw) else { return nil }
        self = status
    }
}

/// The status items of a title's context menu.
///
/// The state the title is already in is shown ticked and cannot be chosen
/// again; the other is a verb. A title outside the library has neither
/// ticked, and the menu never names that state.
struct QuickStatusMenuItems: View {
    let current: QuickStatus?
    let set: (QuickStatus) -> Void

    var body: some View {
        ForEach(QuickStatus.allCases) { status in
            if status == current {
                Button {} label: {
                    Label(status.label, systemImage: "checkmark")
                }
                .disabled(true)
            } else {
                Button {
                    set(status)
                } label: {
                    Label(status.action, systemImage: status.symbol)
                }
            }
        }
    }
}

/// What a long press lifts out of a list: the poster, the name, what it is,
/// and the start of its overview, so a title can be told apart before it is
/// marked, without opening it.
struct TitlePreviewCard: View {
    let posterURL: URL?
    let title: String
    let subtitle: String
    let overview: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 14) {
                PosterView(url: posterURL, title: title)
                    .frame(width: 104)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                VStack(alignment: .leading, spacing: 6) {
                    Text(title)
                        .font(.title3.weight(.bold))
                        .lineLimit(4)
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            if let overview, !overview.isEmpty {
                Text(overview)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .lineLimit(7)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(16)
        .frame(width: 330, alignment: .leading)
        .background(Color(.secondarySystemGroupedBackground))
    }
}

/// The circle on a selectable title: empty, or filled and ticked.
struct SelectionMark: View {
    let isSelected: Bool
    /// Drawn over a poster, where it needs a shadow and a dark disc to read
    /// on pale art; otherwise on a card, in the list's own colours.
    var onArtwork = false

    var body: some View {
        Group {
            if isSelected {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(Color.white, Color.accentColor)
            } else {
                Image(systemName: "circle")
                    .foregroundStyle(onArtwork ? Color.white : Color.secondary)
            }
        }
        .font(.title2)
        .symbolRenderingMode(.palette)
        .background {
            if onArtwork && !isSelected {
                Circle().fill(Color.black.opacity(0.3))
            }
        }
        .shadow(color: .black.opacity(onArtwork ? 0.3 : 0), radius: 2)
        .accessibilityHidden(true)
    }
}

/// A long press's menu and preview, only while the screen is not selecting:
/// in selection mode a press is a tick, and a menu would get in its way.
///
/// Always applied, with no items while selecting (the system shows no menu
/// for empty items), rather than added and taken away: swapping modifiers
/// would give every row a new identity on entering selection, reloading
/// the posters and skipping the selection marks' transition.
struct TitleContextMenu<Items: View, Preview: View>: ViewModifier {
    let isEnabled: Bool
    @ViewBuilder let items: () -> Items
    @ViewBuilder let preview: () -> Preview

    func body(content: Content) -> some View {
        content.contextMenu {
            if isEnabled { items() }
        } preview: {
            preview()
        }
    }
}

/// What a long press offers, as VoiceOver actions, and whether a title is
/// ticked while selecting.
struct QuickStatusAccessibility: ViewModifier {
    let isSelecting: Bool
    let isSelected: Bool
    let current: QuickStatus?
    let set: (QuickStatus) -> Void
    /// Library only.
    var remove: (() -> Void)?

    func body(content: Content) -> some View {
        content
            .accessibilityAddTraits(isSelecting && isSelected ? .isSelected : [])
            .accessibilityActions {
                if !isSelecting {
                    ForEach(QuickStatus.allCases.filter { $0 != current }) { status in
                        Button(status.action) { set(status) }
                    }
                    if let remove {
                        Button("Remove from library", action: remove)
                    }
                }
            }
    }
}

/// The bar under a selection: how many, and what to do with them.
///
/// Put in the bottom toolbar while selecting, where the tab bar was, as
/// Photos and Files do.
struct SelectionActions: ToolbarContent {
    let count: Int
    let set: (QuickStatus) -> Void
    /// Library only: take the selected titles out of the library.
    var remove: (() -> Void)?

    var body: some ToolbarContent {
        ToolbarItemGroup(placement: .bottomBar) {
            Button {
                set(.watched)
            } label: {
                Label(QuickStatus.watched.label, systemImage: QuickStatus.watched.symbol)
                    .labelStyle(.titleAndIcon)
            }
            .disabled(count == 0)
            Spacer()
            Button {
                set(.watchlist)
            } label: {
                Label(QuickStatus.watchlist.label, systemImage: QuickStatus.watchlist.symbol)
                    .labelStyle(.titleAndIcon)
            }
            .disabled(count == 0)
            if let remove {
                Spacer()
                Button(role: .destructive, action: remove) {
                    Label("Remove", systemImage: "trash")
                }
                .disabled(count == 0)
                .accessibilityLabel(Text("Remove from library"))
            }
        }
    }
}

/// "3 selected", or "Select titles" before the first tick.
func selectionTitle(_ count: Int) -> String {
    count == 0 ? String(localized: "Select titles") : String(localized: "\(count) selected")
}

/// The question before a selection is removed, with one title said as one.
func bulkRemovalQuestion(_ count: Int) -> String {
    count == 1
        ? String(localized: "Remove 1 title from your library?")
        : String(localized: "Remove \(count) titles from your library?")
}
