import SwiftUI
import WatchGuruAPI

/// The two statuses a title can be given without opening it (#159): from a
/// long press on one title, or from the bar under a selection of many.
///
/// "Watched" is the COMPLETED status. For a series the server also ticks
/// every aired episode (#168), wherever the status is set.
enum QuickStatus: String, CaseIterable, Identifiable, Sendable {
    case watched = "COMPLETED"  // not copy
    case watchlist = "WATCHLIST"  // not copy

    var id: Self { self }

    /// The verb on a menu item, for a title that is not in this state yet.
    ///
    /// For a series "Watched" is about all of it, and says so: the same words
    /// as on Up Next, where they mark one episode, cost people their place
    /// (#415).
    func action(isSeries: Bool) -> LocalizedStringKey {
        switch self {
        case .watched: isSeries ? "Mark all episodes watched" : "Mark watched"
        case .watchlist: "Add to Watchlist"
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

    /// `action` and `label` as strings, for a UIKit menu, which takes no
    /// `LocalizedStringKey`. The same keys, so one translation serves both.
    func actionText(isSeries: Bool) -> String {
        switch self {
        case .watched:
            isSeries ? String(localized: "Mark all episodes watched") : String(localized: "Mark watched")
        case .watchlist: String(localized: "Add to Watchlist")
        }
    }

    var labelText: String {
        switch self {
        case .watched: String(localized: "Watched")
        case .watchlist: String(localized: "Watchlist")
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
func quickStatusMenuItems(
    current: QuickStatus?, isSeries: Bool, set: @escaping (QuickStatus) -> Void
) -> [TitleMenuItem] {
    QuickStatus.allCases.map { status in
        status == current
            ? TitleMenuItem(title: status.labelText, systemImage: "checkmark", isDone: true) {}
            : TitleMenuItem(title: status.actionText(isSeries: isSeries), systemImage: status.symbol) { set(status) }
    }
}

/// The status items of a Library title's context menu (#458): marking it
/// watched, one tap away, and a submenu with all five statuses, the current
/// one ticked. On hold and Dropped were only on the title's own screen.
@MainActor
func libraryStatusMenuItems(
    current: WatchlistItemResponse.Status, isSeries: Bool, set: @escaping (UpdateWatchlistItem.Status) -> Void
) -> [TitleMenuItem] {
    let all = TitleMenuItem(
        title: String(localized: "Status"),
        systemImage: current.style.symbol,
        detail: LibraryEntryView.label(for: .init(rawValue: current.rawValue) ?? .unknownDefaultOpenApi),
        choices: LibraryEntryView.statuses.map { status in
            let isCurrent = status.rawValue == current.rawValue
            return TitleMenuItem(
                title: LibraryEntryView.label(for: status),
                systemImage: WatchlistItemResponse.Status(rawValue: status.rawValue)?.style.symbol ?? "bookmark",
                isChosen: isCurrent
            ) {
                // The ticked one again changes nothing.
                if !isCurrent { set(status) }
            }
        }
    )
    guard current != .completed else { return [all] }
    return [
        TitleMenuItem(
            title: QuickStatus.watched.actionText(isSeries: isSeries), systemImage: QuickStatus.watched.symbol
        ) { set(.completed) },
        all,
    ]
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
                        .foregroundStyle(Color.textSecondary)
                        .lineLimit(2)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            if let overview, !overview.isEmpty {
                Text(overview)
                    .font(.callout)
                    .foregroundStyle(Color.textSecondary)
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
                    .foregroundStyle(Color.onAccent, Color.accentColor)
            } else {
                Image(systemName: "circle")
                    .foregroundStyle(onArtwork ? Color.white : Color.textSecondary)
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

/// What a long press offers, as VoiceOver actions, and whether a title is
/// ticked while selecting.
struct QuickStatusAccessibility: ViewModifier {
    let isSelecting: Bool
    let isSelected: Bool
    let isSeries: Bool
    let current: QuickStatus?
    let set: (QuickStatus) -> Void
    /// Library only: the other statuses, and what they are chosen with (#458).
    var others: [UpdateWatchlistItem.Status] = []
    var setOther: (UpdateWatchlistItem.Status) -> Void = { _ in }
    /// Library only.
    var remove: (() -> Void)?
    /// Starts selecting with this title ticked, as the long press's "Select"
    /// does (#246): without it VoiceOver users had no way into selection.
    var select: (() -> Void)?

    func body(content: Content) -> some View {
        content
            .accessibilityAddTraits(isSelecting && isSelected ? .isSelected : [])
            .accessibilityActions {
                if !isSelecting {
                    ForEach(QuickStatus.allCases.filter { $0 != current }) { status in
                        Button(status.action(isSeries: isSeries)) { set(status) }
                    }
                    ForEach(others, id: \.self) { status in
                        Button {
                            setOther(status)
                        } label: {
                            Text(verbatim: "\(String(localized: "Status")), \(LibraryEntryView.label(for: status))")
                        }
                    }
                    if let select {
                        Button("Select") {
                            select()
                            // Says where the user now is, as the bar that
                            // appears says it on screen.
                            AccessibilityNotification.Announcement(
                                String(localized: "\(1) selected")
                            ).post()
                        }
                    }
                    if let remove {
                        Button("Remove from library", action: remove)
                    }
                }
            }
    }
}

/// The bar under a selection: what to do with the ticked titles.
///
/// A solid bar of labelled buttons in the tab bar's place, set in with
/// `safeAreaInset`, rather than bottom-toolbar items: on iOS 26 those become
/// small see-through glass bubbles, icon only, that vanished on posters.
/// "Watched" is the filled, accent button as the action people come here
/// for; "Watchlist" is tinted; removal is a red icon at the end.
struct SelectionActionBar: View {
    let count: Int
    let set: (QuickStatus) -> Void
    /// Library only: take the selected titles out of the library.
    var remove: (() -> Void)?
    /// Stops selecting, for when the navigation bar and its Done are hidden
    /// (Search while the search is active).
    var done: (() -> Void)?

    var body: some View {
        // Side by side when the words fit; stacked full width when they do
        // not (accessibility text sizes, a narrow phone, German).
        // Top-aligned, so the close button sits by the first row when the
        // actions stack.
        HStack(alignment: .top, spacing: 10) {
            if let done {
                // Never disabled: leaving works with nothing ticked.
                Button(action: done) {
                    Image(systemName: "xmark")
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.circle)
                .accessibilityLabel(Text("Done"))
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { buttons(stacked: false) }
                VStack(spacing: 8) { buttons(stacked: true) }
            }
            .buttonBorderShape(.capsule)
            .disabled(count == 0)
        }
        .labelStyle(.titleAndIcon)
        .font(.body.weight(.semibold))
        .controlSize(.large)
        .padding(.horizontal, 16)
        .padding(.top, 12)
        .padding(.bottom, 8)
        // A readable width on an iPad rather than two 500pt capsules.
        .frame(maxWidth: 560)
        .frame(maxWidth: .infinity)
        .background(.bar)
        .overlay(alignment: .top) { Divider() }
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    /// - Parameter stacked: full-width rows, where removal has room for its
    ///   word; side by side it is a trash icon, so three buttons still fit.
    @ViewBuilder
    private func buttons(stacked: Bool) -> some View {
        Button {
            set(.watched)
        } label: {
            Label(QuickStatus.watched.label, systemImage: "checkmark.circle.fill")
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
                .frame(maxWidth: .infinity)
        }
        // The app's prominent style, which keeps the label legible on the
        // pale dark-mode accent (plain borderedProminent is about 1.8:1).
        .prominentAction()

        Button {
            set(.watchlist)
        } label: {
            Label(QuickStatus.watchlist.label, systemImage: "bookmark.fill")
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
                .frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)

        if let remove {
            Button(role: .destructive, action: remove) {
                if stacked {
                    Label("Remove", systemImage: "trash")
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                        .frame(maxWidth: .infinity)
                } else {
                    Image(systemName: "trash")
                }
            }
            .buttonStyle(.bordered)
            // The adaptive glyph red, legible on the bar in light and dark.
            .tint(Color.negative)
            .accessibilityLabel(Text("Remove from library"))
        }
    }
}

/// "3 selected", or "Select titles" before the first tick.
func selectionTitle(_ count: Int) -> String {
    count == 0 ? String(localized: "Select titles") : String(localized: "\(count) selected")
}

/// The question before a selection is removed, with one title said as one.
func bulkRemovalQuestion(_ count: Int) -> String {
    String(localized: "Remove \(count) titles from your library?")
}
