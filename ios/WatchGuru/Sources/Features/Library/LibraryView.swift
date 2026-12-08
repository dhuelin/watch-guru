import SwiftUI
import WatchGuruAPI

struct LibraryView: View {

    @Environment(Session.self) private var session
    @State private var model: LibraryModel?
    /// The row a swipe asked to remove, held until the user confirms.
    @State private var pendingRemoval: WatchlistItemResponse?
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Group {
            if let model {
                content(model)
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Library")
        .task {
            if model == nil {
                let created = LibraryModel(client: session.client, offline: session.offline)
                model = created
                await created.load()
            }
        }
        .screenView(.library)
    }

    @ViewBuilder
    private func content(_ model: LibraryModel) -> some View {
        @Bindable var model = model

        Group {
            if let items = model.state.value {
                grid(items, model: model)
            } else {
                // No scrolling content here, so the chips simply sit under
                // the large title, where the grid's pinned header puts them.
                VStack(spacing: 0) {
                    filterChips(model)
                    placeholder(model)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                .background(Color.screenBackground)
            }
        }
        .navigationDestination(for: Int64.self) { titleId in
            TitleDetailView(titleId: titleId)
        }
        // A swipe is easy to make by accident, and a removal takes the rating
        // and status with it, so it asks first.
        .confirmationDialog(
            pendingRemoval.map { String(localized: "Remove \($0.title.primaryTitle) from your library?") } ?? "",
            isPresented: Binding(
                get: { pendingRemoval != nil },
                set: { if !$0 { pendingRemoval = nil } }
            ),
            titleVisibility: .visible,
            presenting: pendingRemoval
        ) { item in
            Button("Remove from library", role: .destructive) {
                Task { await model.remove(item) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("Its status and your rating go with it. Your viewing history is kept.")
        }
    }

    @ViewBuilder
    private func placeholder(_ model: LibraryModel) -> some View {
        switch model.state {
        case .loading:
            SkeletonList()
        case .failed(let failure):
            FailureView(failure: failure) { Task { await model.load() } }
        default:
            if let filter = model.filter {
                // The library is not empty, the filter is. Saying "nothing
                // tracked yet" here told someone with ten titles to go and
                // add one.
                ContentUnavailableView {
                    Label(emptyTitle(for: filter), systemImage: "line.3.horizontal.decrease.circle")
                } actions: {
                    Button("Show all") { model.filter = nil }
                }
            } else {
                ContentUnavailableView(
                    "Nothing tracked yet",
                    systemImage: "books.vertical",
                    description: Text("Search for a film or series to get started.")
                )
            }
        }
    }

    /// The library as a shelf of posters at every width: three across on a
    /// phone, as many as fit on an iPad. Posters are what people recognise a
    /// title by. Removal is in each poster's context menu, with the same
    /// confirmation the swipe used to ask.
    private func grid(_ items: [WatchlistItemResponse], model: LibraryModel) -> some View {
        // The chips are the grid's pinned section header, inside the scroll
        // view, the way Apple Music, the TV app and the App Store put filters
        // under a large title. As a safe-area inset over the scroll view they
        // sat where the large title belongs and hid it until a pull to
        // refresh. Here the title shows, collapses into the bar as the shelf
        // scrolls, and the chips stay pinned just under it.
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0, pinnedViews: [.sectionHeaders]) {
                Section {
                    shelf(items)
                } header: {
                    filterChips(model)
                }
            }
        }
        .background(Color.screenBackground)
        .refreshable { await model.load() }
    }

    private func shelf(_ items: [WatchlistItemResponse]) -> some View {
        LazyVGrid(columns: columns, alignment: .leading, spacing: sizeClass == .regular ? PosterGrid.spacing : 16) {
            ForEach(items, id: \.id) { item in
                NavigationLink(value: item.title.id) {
                    LibraryPosterCell(item: item)
                }
                .buttonStyle(.plain)
                // VoiceOver reaches removal directly, without the
                // long press the context menu needs.
                .accessibilityAction(named: Text("Remove from library")) {
                    pendingRemoval = item
                }
                .contextMenu {
                    Button(role: .destructive) {
                        pendingRemoval = item
                    } label: {
                        Label("Remove from library", systemImage: "trash")
                    }
                }
            }
        }
        .padding([.horizontal, .bottom])
        .padding(.top, 4)
    }

    /// Three columns on a phone, two at accessibility text sizes so a title
    /// under a poster still has room for a few words; the adaptive grid on
    /// an iPad.
    private var columns: [GridItem] {
        if sizeClass == .regular { return PosterGrid.columns }
        let count = typeSize.isAccessibilitySize ? 2 : 3
        return Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: count)
    }

    private func filterChips(_ model: LibraryModel) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                FilterChip(title: Text("All"), isSelected: model.filter == nil) {
                    model.filter = nil
                }
                ForEach(WatchlistControllerAPI.Status_listWatchlist.allCases, id: \.self) { status in
                    FilterChip(title: Text(label(for: status)), isSelected: model.filter == status) {
                        model.filter = status
                    }
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)
        }
        .background(Color.screenBackground)
    }

    /// One sentence per status rather than "Nothing %@": German declines what
    /// English leaves alone, and "nichts auf Pause" is not "nichts abgebrochen".
    private func emptyTitle(for status: WatchlistControllerAPI.Status_listWatchlist) -> String {
        switch status {
        case .watchlist: String(localized: "Nothing on your watchlist")
        case .watching: String(localized: "Nothing you're watching")
        case .completed: String(localized: "Nothing completed")
        case .onHold: String(localized: "Nothing on hold")
        case .dropped: String(localized: "Nothing dropped")
        }
    }

    private func label(for status: WatchlistControllerAPI.Status_listWatchlist) -> String {
        switch status {
        case .watchlist: String(localized: "Watchlist")
        case .watching: String(localized: "Watching")
        case .completed: String(localized: "Completed")
        case .onHold: String(localized: "On hold")
        case .dropped: String(localized: "Dropped")
        }
    }
}

/// One title on the shelf: its poster with how far in along the bottom
/// edge, then its name and where it stands.
private struct LibraryPosterCell: View {
    let item: WatchlistItemResponse

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            PosterView(
                url: item.title.posterUrl.flatMap(URL.init(string:)),
                title: item.title.primaryTitle
            )
            .overlay(alignment: .bottom) {
                if let progress = item.progress, progress.airedEpisodes > 0, item.status != .completed {
                    ProgressStrip(fraction: Double(progress.watchedEpisodes) / Double(progress.airedEpisodes))
                }
            }
            .overlay(alignment: .topTrailing) {
                if item.status == .completed {
                    Image(systemName: "checkmark.circle.fill")
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, .green)
                        .font(.title3)
                        .padding(6)
                        .accessibilityHidden(true)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .shadow(color: .black.opacity(0.15), radius: 6, y: 3)

            Text(item.title.primaryTitle)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.primary)
                .lineLimit(2)
                .multilineTextAlignment(.leading)

            LibraryStatusCaption(item: item)
        }
        // One element for VoiceOver: the title, its status and its progress.
        .accessibilityElement(children: .combine)
    }
}

/// Where a title stands, under its poster: the status with its icon, and for
/// a series how many episodes are watched.
private struct LibraryStatusCaption: View {
    let item: WatchlistItemResponse

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            // Icon and label alongside the colour: status is never conveyed
            // by colour alone.
            Label {
                Text(item.status.style.label)
                    .foregroundStyle(item.status.style.textColor)
            } icon: {
                Image(systemName: item.status.style.symbol)
                    .foregroundStyle(item.status.style.color)
            }
            .font(.caption)
            .labelStyle(CompactLabelStyle())

            // Nil for films, which have no episode progress.
            if let progress = item.progress, item.status != .completed {
                Text("\(progress.watchedEpisodes) of \(progress.airedEpisodes) watched")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
        }
    }
}

/// A label with its icon tight against the text, for captions under a
/// poster where the system's spacing leaves too little room for the word.
private struct CompactLabelStyle: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 4) {
            configuration.icon
            configuration.title.lineLimit(1)
        }
    }
}
