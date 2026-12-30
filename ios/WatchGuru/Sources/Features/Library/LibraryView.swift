import SwiftUI
import TipKit
import WatchGuruAPI

struct LibraryView: View {

    @Environment(Session.self) private var session
    @State private var model: LibraryModel?
    /// The row a swipe asked to remove, held until the user confirms.
    @State private var pendingRemoval: WatchlistItemResponse?
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var typeSize
    /// Posters or rows, as last chosen on this device; posters until then.
    @AppStorage(CollectionLayout.libraryKey) private var layout = CollectionLayout.grid
    /// The last `watchRevision` this screen has loaded after.
    @State private var seenWatchRevision = 0
    /// The title a list row opened. A button rather than a link, so the card
    /// can show it is pressed (see `PressableCardStyle`).
    @State private var opened: Int64?
    /// A list somebody shared, open from its link (#295).
    @State private var sharedList: SharedListLink?
    /// Multi-select (#159): whether a tap ticks rather than opens, and what
    /// is ticked, by library item id.
    @State private var selecting = false
    @State private var selection: Set<Int64> = []
    /// Asked before the selection's removal, as a single removal asks.
    @State private var confirmingBulkRemoval = false
    /// Bumped when a quick status lands, for the haptic.
    @State private var statusChanges = 0
    /// The question before a series is set to Watched (#415).
    @State private var watchedRequest: WatchedRequest?
    /// Pairs each card with the detail screen it zooms into (#221).
    @Namespace private var zoom
    /// Whether the open title came from its long-press preview, the one way
    /// in that zooms (#300).
    @State private var openedFromPreview = false
    /// The search box's text; filters the loaded library on the phone (#228).
    @State private var query = ""
    /// The Anime chip (#263): narrows what is loaded, like the search box.
    @State private var animeOnly = false
    @AppStorage(LibrarySort.storageKey) private var sort = LibrarySort.recentlyAdded
    /// The title whose "Add to list" sheet is open (#256).
    @State private var addingToList: AddToListTarget?
    /// The one-time tip about touching and holding a title (#336).
    @State private var holdTipAvailable = false
    @State private var bringingHistory = false

    var body: some View {
        Group {
            if let model {
                content(model)
            } else {
                ProgressView()
            }
        }
        // The large title stays, as in Photos and Mail; only its words change.
        .navigationTitle(selecting ? selectionTitle(selection.count) : String(localized: "Library"))
        .task {
            if model == nil {
                let created = LibraryModel(client: session.client, offline: session.offline)
                seenWatchRevision = session.watchRevision
                model = created
                await created.load()
            } else if let model, model.wantsAnswer {
                // A first load cut short by leaving the tab is tried again
                // (#298).
                await model.load()
            }
        }
        // Episodes marked elsewhere, or brought in by a Plex or Trakt sync,
        // move the progress bars here, so the shelf reloads behind the scenes.
        .task(id: session.watchRevision) {
            guard session.watchRevision > seenWatchRevision, let model else { return }
            seenWatchRevision = session.watchRevision
            await model.load()
        }
        // A visit towards the tip, once there is a title to hold.
        .task(id: hasTitles) {
            if hasTitles { await GestureTips.countVisit(.library) }
        }
        .gestureTip(LibraryHoldTip(), name: .library, isShown: $holdTipAvailable)
        // Here rather than on the empty shelf that offers it, which the first
        // imported titles replace.
        .sheet(isPresented: $bringingHistory) { BringHistoryView() }
        .screenView(.library)
    }

    private var hasTitles: Bool {
        model?.state.value?.isEmpty == false
    }

    /// Not while selecting, which is what part of it teaches, and not over
    /// a search with nothing to hold.
    private var showsHoldTip: Bool {
        holdTipAvailable && !selecting && hasTitles && query.isEmpty
    }

    @ViewBuilder
    private func content(_ model: LibraryModel) -> some View {
        @Bindable var model = model

        // One scroll view in every state, the chips as its first row. They
        // used to be a safe-area inset over the content, which took the
        // place of the large title and hid it until a pull to refresh. Now
        // the title shows, the chips sit under it and scroll away with the
        // shelf, the way Apple Music's library and the TV app do it, and
        // the title collapses into the bar on scroll in every state. The
        // rows are a List of their own, with the chips as its first row.
        Group {
            if let items = model.state.value, layout == .list {
                let shown = sort.arranged(items, query: query, animeOnly: animeOnly)
                rows(shown, model: model)
                    // Over the same list, so typing never swaps containers
                    // and the bar keeps its state.
                    .overlay {
                        if shown.isEmpty && !query.isEmpty {
                            ContentUnavailableView.search(text: query)
                        } else if shown.isEmpty && animeOnly {
                            noAnime
                        }
                    }
            } else {
                ScrollView {
                    // Lazy, so the posters below the fold still load as they scroll in.
                    LazyVStack(alignment: .leading, spacing: 0) {
                        filterChips(model)
                        if showsHoldTip {
                            TipView(LibraryHoldTip())
                                .padding(.horizontal)
                                .padding(.bottom, 8)
                                .onAppear { GestureTips.shown(.library) }
                        }
                        if let items = model.state.value {
                            let shown = sort.arranged(items, query: query, animeOnly: animeOnly)
                            if shown.isEmpty && !query.isEmpty {
                                ContentUnavailableView.search(text: query)
                                    .padding(.top, 40)
                            } else if shown.isEmpty && animeOnly {
                                noAnime
                                    .padding(.top, 40)
                            } else {
                                shelf(shown, model: model)
                            }
                        } else {
                            placeholder(model)
                        }
                    }
                }
                .background(Color.screenBackground)
            }
        }
        .pullToRefresh { await model.load() }
        // Searches the titles already in the library, on the phone (#228).
        .searchable(text: $query, prompt: "Search your library")
        .toolbar {
            if selecting {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { endSelecting() }
                        .fontWeight(.semibold)
                }
            } else {
                // The user's own lists (#256), on the leading side as Mail
                // keeps its mailboxes there, away from the view options.
                ToolbarItem(placement: .topBarLeading) {
                    NavigationLink {
                        ListsView()
                    } label: {
                        Label("Lists", systemImage: "list.bullet.rectangle.portrait")
                    }
                }
                // Layout and sort in one menu, as Files and Photos group
                // their view options (#228), so the bar keeps two buttons.
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Picker("Show as", selection: $layout) {
                            Label("Grid", systemImage: "square.grid.2x2").tag(CollectionLayout.grid)
                            Label("List", systemImage: "list.bullet").tag(CollectionLayout.list)
                        }
                        .pickerStyle(.inline)
                        Picker("Sort by", selection: $sort) {
                            ForEach(LibrarySort.allCases) { option in
                                Text(option.label).tag(option)
                            }
                        }
                        .pickerStyle(.inline)
                    } label: {
                        Label("View options", systemImage: "ellipsis.circle")
                    }
                    .accessibilityValue(Text(sort.label))
                    .sensoryFeedback(.selection, trigger: layout)
                }
                if model.state.value?.isEmpty == false {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Select") { selecting = true }
                    }
                }
            }
        }
        // The selection's actions take the tab bar's place, as in Photos.
        .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
        .safeAreaInset(edge: .bottom) {
            if selecting {
                SelectionActionBar(
                    count: selection.count,
                    set: { status in apply(status.updateStatus, to: selection, model: model) },
                    remove: { confirmingBulkRemoval = true }
                )
            }
        }
        .animation(.snappy(duration: 0.2), value: selecting)
        .sensoryFeedback(.selection, trigger: model.filter)
        .sensoryFeedback(.success, trigger: statusChanges)
        // A refused bulk change (#367): the rows have gone back, and this
        // says why, so the user knows to try again.
        .alert(
            Text(verbatim: model.actionFailure?.message ?? ""),
            isPresented: Binding(get: { model.actionFailure != nil }, set: { if !$0 { model.actionFailure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        // A filter change hides ticked titles; acting on what cannot be seen
        // surprises, so a new filter starts a new selection, as in Photos.
        .onChange(of: model.filter) { selection = [] }
        // A search hides titles; acting on ticked ones out of sight surprises.
        .onChange(of: query) { selection = [] }
        .onChange(of: animeOnly) { selection = [] }
        .sensoryFeedback(.selection, trigger: animeOnly)
        .confirmationDialog(
            bulkRemovalQuestion(selection.count),
            isPresented: $confirmingBulkRemoval,
            titleVisibility: .visible
        ) {
            Button("Remove from library", role: .destructive) {
                let ids = selection
                endSelecting()
                Task { await model.remove(itemIds: ids) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Their status and your ratings go with them. Your viewing history is kept.")
        }
        .asksBeforeWatched($watchedRequest)
        .sheet(item: $addingToList) { target in
            AddToListView(target: target)
        }
        // A tap slides the title in, so it can be swiped back from anywhere
        // as in Notes; only the long-press preview zooms into it (#300).
        .navigationDestination(for: Int64.self) { titleId in
            TitleDetailView(titleId: titleId)
        }
        .navigationDestination(item: $opened) { titleId in
            TitleDetailView(titleId: titleId)
                .zoomTransition(from: titleId, in: zoom, enabled: openedFromPreview)
        }
        // A list somebody shared (#295), from watchguru://lists/shared/{token}.
        // Taken at once, so the same link tapped again later is a new one.
        .onChange(of: DeepLinks.shared.pendingSharedList, initial: true) { _, link in
            guard let link else { return }
            DeepLinks.shared.pendingSharedList = nil
            sharedList = link
        }
        .navigationDestination(item: $sharedList) { link in
            SharedListView(token: link.token).id(link)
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
            // The shape of the layout that will arrive, so nothing jumps.
            if layout == .list {
                SkeletonList(style: .insetGrouped)
                    .scrollContentBackground(.hidden)
                    .containerRelativeFrame(.vertical) { height, _ in height * 0.8 }
            } else {
                skeletonShelf
            }
        case .failed(let failure):
            FailureView(failure: failure) { Task { await model.load() } }
                .containerRelativeFrame(.vertical) { height, _ in height * 0.7 }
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
                .containerRelativeFrame(.vertical) { height, _ in height * 0.7 }
            } else {
                ContentUnavailableView {
                    Label("Nothing tracked yet", systemImage: "books.vertical")
                } description: {
                    Text("Search for a film or series to get started.")
                } actions: {
                    FindSomethingButton()
                    BringHistoryButton { bringingHistory = true }
                }
                .containerRelativeFrame(.vertical) { height, _ in height * 0.7 }
            }
        }
    }

    /// Grey posters in the shelf's own grid while it loads, so the screen
    /// does not change shape when the real one arrives.
    private var skeletonShelf: some View {
        LazyVGrid(columns: columns, alignment: .leading, spacing: sizeClass == .regular ? PosterGrid.spacing : 16) {
            ForEach(0..<9, id: \.self) { _ in
                VStack(alignment: .leading, spacing: 6) {
                    RoundedRectangle(cornerRadius: 8)
                        .fill(Color.secondary.opacity(0.15)) // a11y: glyph
                        .aspectRatio(Artwork.posterAspectRatio, contentMode: .fit)
                    RoundedRectangle(cornerRadius: 3)
                        .fill(Color.secondary.opacity(0.15)) // a11y: glyph
                        .frame(height: 12)
                        .padding(.trailing, 16)
                }
            }
        }
        .padding([.horizontal, .bottom])
        .padding(.top, 4)
        .accessibilityElement()
        .accessibilityLabel(Text("Loading"))
    }

    /// The library as a shelf of posters at every width: three across on a
    /// phone, as many as fit on an iPad. Posters are what people recognise a
    /// title by. Removal is in each poster's context menu, with the same
    /// confirmation the swipe used to ask.
    private func shelf(_ items: [WatchlistItemResponse], model: LibraryModel) -> some View {
        LazyVGrid(columns: columns, alignment: .leading, spacing: sizeClass == .regular ? PosterGrid.spacing : 16) {
            ForEach(items, id: \.id) { item in
                Group {
                    if selecting {
                        Button {
                            toggle(item)
                        } label: {
                            LibraryPosterCell(item: item)
                                .overlay(alignment: .topLeading) {
                                    SelectionMark(isSelected: selection.contains(item.id), onArtwork: true)
                                        .padding(6)
                                }
                        }
                        .buttonStyle(.plain)
                    } else {
                        NavigationLink(value: item.title.id) {
                            LibraryPosterCell(item: item)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .zoomSource(id: item.title.id, in: zoom)
                .modifier(itemMenu(item, model: model, cornerRadius: TitleContextMenuMetrics.posterCornerRadius))
                .modifier(itemAccessibility(item, model: model, offersRemoval: true))
            }
        }
        .padding([.horizontal, .bottom])
        .padding(.top, 4)
    }

    /// The library as rows: a small poster, the name, where it stands and how
    /// far in. For scanning a long library by name, where a shelf makes you
    /// look at every cover. A list rather than the shelf's scroll view, so a
    /// row has the swipe to remove that a poster cannot.
    private func rows(_ items: [WatchlistItemResponse], model: LibraryModel) -> some View {
        List {
            // The chips as the list's first row, so they scroll away with it
            // exactly as they do above the shelf.
            // No margin of their own: the list's section inset already
            // lines the first chip up with the cards.
            filterChips(model, margin: 0)
                .listRowInsets(EdgeInsets())
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
                .listSectionSeparator(.hidden)
            if showsHoldTip {
                // Like the chips: the section inset lines it up with the cards.
                TipView(LibraryHoldTip())
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .onAppear { GestureTips.shown(.library) }
            }
            ForEach(items, id: \.id) { item in
                CardRow {
                    Button {
                        if selecting { toggle(item) } else { openedFromPreview = false; opened = item.title.id }
                    } label: {
                        HStack(spacing: 0) {
                            if selecting {
                                SelectionMark(isSelected: selection.contains(item.id))
                                    .padding(.leading, TitleRowMetrics.padding.leading)
                                    .transition(.move(edge: .leading).combined(with: .opacity))
                            }
                            LibraryRow(item: item)
                        }
                    }
                    // The whole card darkens under the finger, edge to edge.
                    .buttonStyle(PressableCardStyle())
                    .listRowInsets(EdgeInsets())
                    .zoomSource(id: item.title.id, in: zoom)
                    .modifier(itemMenu(item, model: model))
                    // The swipe already offers removal to VoiceOver.
                    .modifier(itemAccessibility(item, model: model, offersRemoval: false))
                    // Not destructive-roled: that removes the row the moment
                    // the swipe ends, before the dialog has asked anything.
                    // VoiceOver offers the swipe as an action of its own, so
                    // the row needs no separate accessibility action.
                    .swipeActions(edge: .trailing) {
                        if !selecting {
                            Button {
                                pendingRemoval = item
                            } label: {
                                Label("Remove from library", systemImage: "trash")
                            }
                            .tint(Color.negativeFill)
                        }
                    }
                }
            }
        }
        .cardList(spacing: 6)
        // On an iPad, rows a readable width rather than 1,000pt long.
        .contentMargins(.horizontal, sizeClass == .regular ? ListWidth.regularMargin : 0, for: .scrollContent)
        .animation(.snappy(duration: 0.2), value: selecting)
    }

    // MARK: - Quick status and selection (#159)

    /// A long press on a title: its preview, its status, a list, Select, and
    /// removal.
    private func itemMenu(
        _ item: WatchlistItemResponse, model: LibraryModel, cornerRadius: CGFloat = TitleContextMenuMetrics.cardCornerRadius
    ) -> some ViewModifier {
        TitleContextMenu(isEnabled: !selecting, cornerRadius: cornerRadius) {
            let statuses = libraryStatusMenuItems(
                current: item.status, isSeries: item.title.titleType == .tvSeries
            ) { status in
                holdUsed()
                apply(status, to: [item.id], model: model)
            }
            return statuses + [
                TitleMenuItem(title: String(localized: "Add to list"), systemImage: "text.badge.plus") {
                    holdUsed()
                    addingToList = AddToListTarget(titleId: item.title.id, name: item.title.primaryTitle)
                },
                TitleMenuItem(title: String(localized: "Select"), systemImage: "checkmark.circle") {
                    holdUsed()
                    selection = [item.id]
                    selecting = true
                },
                TitleMenuItem(
                    title: String(localized: "Remove from library"), systemImage: "trash",
                    isDestructive: true, startsGroup: true
                ) {
                    holdUsed()
                    pendingRemoval = item
                },
            ]
        } open: {
            openedFromPreview = true
            opened = item.title.id
        } preview: {
            TitlePreviewCard(
                posterURL: item.title.posterUrl.flatMap(URL.init(string:)),
                title: item.title.primaryTitle,
                subtitle: item.title.kindAndYear,
                overview: item.title.overview
            )
        }
    }

    /// A long-press action used: the tip about touching and holding is no
    /// longer needed (#336).
    private func holdUsed() {
        LibraryHoldTip().invalidate(reason: .actionPerformed)
    }

    /// VoiceOver reaches what the long press offers directly, and hears
    /// whether a title is ticked while selecting.
    private func itemAccessibility(
        _ item: WatchlistItemResponse, model: LibraryModel, offersRemoval: Bool
    ) -> some ViewModifier {
        QuickStatusAccessibility(
            isSelecting: selecting,
            isSelected: selection.contains(item.id),
            isSeries: item.title.titleType == .tvSeries,
            current: QuickStatus(raw: item.status.rawValue),
            set: { apply($0.updateStatus, to: [item.id], model: model) },
            others: [.watching, .onHold, .dropped].filter { $0.rawValue != item.status.rawValue },
            setOther: { apply($0, to: [item.id], model: model) },
            remove: offersRemoval ? { pendingRemoval = item } : nil,
            select: {
                selection = [item.id]
                selecting = true
            }
        )
    }

    private func toggle(_ item: WatchlistItemResponse) {
        if selection.contains(item.id) {
            selection.remove(item.id)
        } else {
            selection.insert(item.id)
        }
    }

    private func endSelecting() {
        selecting = false
        selection = []
    }

    /// Sets a status on one title or a selection, asking first where a
    /// series would lose its place (#415). A selection stays until answered.
    private func apply(_ status: UpdateWatchlistItem.Status, to ids: Set<Int64>, model: LibraryModel) {
        let items = (model.state.value ?? []).filter { ids.contains($0.id) }
        guard status == .completed, let question = WatchedQuestion.about(items) else {
            set(status, on: ids, model: model)
            return
        }
        watchedRequest = WatchedRequest(question: question) { set(status, on: ids, model: model) }
    }

    /// Leaves selection mode with it, so the rows show their new status at
    /// once.
    private func set(_ status: UpdateWatchlistItem.Status, on ids: Set<Int64>, model: LibraryModel) {
        // Only what is still on screen: a filter change may have taken a
        // ticked title out of view, and acting on what cannot be seen
        // surprises.
        let visible = Set(model.state.value?.map(\.id) ?? []).intersection(ids)
        endSelecting()
        guard !visible.isEmpty else { return }
        Task {
            if await model.setStatus(status, itemIds: visible) { statusChanges += 1 }
            // Up Next and the widget follow a status change; this screen
            // already shows it, so it does not reload itself.
            session.watchRevision += 1
            seenWatchRevision = session.watchRevision
        }
    }

    /// Three columns on a phone, two at accessibility text sizes so a title
    /// under a poster still has room for a few words; the adaptive grid on
    /// an iPad.
    private var columns: [GridItem] {
        if sizeClass == .regular { return PosterGrid.columns }
        let count = typeSize.isAccessibilitySize ? 2 : 3
        return Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: count)
    }

    /// The library has titles, just no anime among them (under this status).
    private var noAnime: some View {
        ContentUnavailableView {
            Label("No anime here yet", systemImage: "line.3.horizontal.decrease.circle")
        } actions: {
            Button("Show all") { animeOnly = false }
        }
    }

    private func filterChips(_ model: LibraryModel, margin: CGFloat = 16) -> some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    FilterChip(title: Text("All"), isSelected: model.filter == nil) {
                        model.filter = nil
                    }
                    .id(Self.chipId(nil))
                    ForEach(WatchlistControllerAPI.Status_listWatchlist.allCases, id: \.self) { status in
                        FilterChip(title: Text(label(for: status)), isSelected: model.filter == status) {
                            model.filter = status
                        }
                        .id(Self.chipId(status))
                    }
                    // Not a status but beside them (#263): anime within whichever
                    // status is chosen, turned on and off on its own.
                    FilterChip(title: Text("Anime"), isSelected: animeOnly) {
                        animeOnly.toggle()
                    }
                }
                // 4 rather than 8: each chip's tap area already reaches 4 pt
                // beyond its capsule.
                .padding(.vertical, 4)
            }
            // Margins on the scroll content rather than padding, so the first
            // chip lines up with the posters and the title yet still scrolls to
            // the screen edge.
            .contentMargins(.horizontal, margin, for: .scrollContent)
            // The chips are rebuilt when the rows give way to the loading or
            // empty state and back (a new filter loads from the placeholder,
            // #369); they come back with the chosen chip in view rather than
            // scrolled to the start.
            .onAppear {
                guard model.filter != nil else { return }
                proxy.scrollTo(Self.chipId(model.filter), anchor: .center)
            }
        }
    }

    private static func chipId(_ status: WatchlistControllerAPI.Status_listWatchlist?) -> String {
        status.map { "chip-\($0.rawValue)" } ?? "chip-all"
    }

    /// One sentence per status rather than "Nothing %@": German declines what
    /// English leaves alone, and "nichts auf Pause" is not "nichts abgebrochen".
    private func emptyTitle(for status: WatchlistControllerAPI.Status_listWatchlist) -> String {
        switch status {
        case .watchlist: String(localized: "Nothing on your Watchlist")
        case .watching: String(localized: "Nothing you're watching")
        case .completed: String(localized: "Nothing watched")
        case .onHold: String(localized: "Nothing on hold")
        case .dropped: String(localized: "Nothing dropped")
        }
    }

    private func label(for status: WatchlistControllerAPI.Status_listWatchlist) -> String {
        switch status {
        case .watchlist: String(localized: "Watchlist")
        case .watching: String(localized: "Watching")
        case .completed: String(localized: "Watched")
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
                if let progress = item.openProgress {
                    ProgressStrip(fraction: Double(progress.watchedEpisodes) / Double(progress.airedEpisodes))
                }
            }
            .overlay(alignment: .topTrailing) {
                // Not while a new episode waits (#401): then the strip and
                // the episode under the poster say where it stands.
                if item.status == .completed, item.openProgress == nil {
                    Image(systemName: "checkmark.circle.fill")
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, .green) // a11y: glyph on artwork
                        .font(.title3)
                        .padding(6)
                        .accessibilityHidden(true)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .zoomArtwork()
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

/// One title as a row, the same height as every other: a poster beside three
/// lines that are always there, like a connection in the SBB app.
///
/// 1. the name, on one line;
/// 2. for a series under way, a bar of how far in with "watched/aired" at its
///    end; otherwise what it is and when ("Film · 2019");
/// 3. where it stands, with a short fact on the right: episodes left, the
///    running time of a film, or the completed check.
///
/// A line with nothing to say still holds its place, so a long name or a film
/// never makes a row taller than the next.
private struct LibraryRow: View {
    let item: WatchlistItemResponse

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // At accessibility sizes the poster goes above the text rather than
        // beside it: beside, it squeezed a title into "Saltwater Ki…". Rows
        // may then grow; equal height matters less than reading the name.
        let large = typeSize.isAccessibilitySize
        let layout = large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 12))

        layout {
            PosterView(
                url: item.title.posterUrl.flatMap(URL.init(string:)),
                title: item.title.primaryTitle
            )
            .frame(width: large ? TitleRowMetrics.accessibilityPosterWidth : TitleRowMetrics.posterWidth)
            .zoomArtwork()

            VStack(alignment: .leading, spacing: TitleRowMetrics.lineSpacing) {
                Text(item.title.primaryTitle)
                    .font(.headline)
                    .lineLimit(large ? 4 : 1)

                middleLine

                // Stacked at accessibility sizes, so the status is not cut
                // short to make room for the fact beside it.
                let factLayout = large
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                    : AnyLayout(HStackLayout(spacing: 8))
                factLayout {
                    LibraryStatusLabel(item: item)
                    if !large { Spacer(minLength: 0) }
                    trailingFact
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(TitleRowMetrics.padding)
        .accessibilityElement(children: .combine)
    }

    private var openProgress: SeriesProgress? { item.openProgress }

    @ViewBuilder
    private var middleLine: some View {
        if let progress = openProgress {
            HStack(spacing: 8) {
                if let next = progress.nextPosition {
                    Text(next.short)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.tint)
                        .monospacedDigit()
                        .fixedSize()
                        .accessibilityLabel(next.spoken)
                }
                ProgressView(value: Double(progress.watchedEpisodes), total: Double(progress.airedEpisodes))
                    // Room for the bar beside the place and the count at the
                    // largest text sizes.
                    .frame(minWidth: 24)
                    // The count beside it says the same in words.
                    .accessibilityHidden(true)
                Text(verbatim: "\(progress.watchedEpisodes)/\(progress.airedEpisodes)")
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
                    .accessibilityLabel(Text("\(progress.watchedEpisodes) of \(progress.airedEpisodes) watched"))
            }
        } else {
            Text(item.title.kindAndYear)
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
                .lineLimit(1)
        }
    }

    @ViewBuilder
    private var trailingFact: some View {
        if item.status == .completed, openProgress == nil {
            Image(systemName: "checkmark.circle.fill")
                .symbolRenderingMode(.palette)
                .foregroundStyle(.white, Color.positive)
                .font(.subheadline)
                .accessibilityHidden(true)
        } else if let progress = openProgress, progress.airedEpisodes > progress.watchedEpisodes {
            Text("\(progress.airedEpisodes - progress.watchedEpisodes) left")
                .font(.caption)
                .foregroundStyle(Color.textSecondary)
                .monospacedDigit()
        } else if item.title.titleType == .movie, let minutes = item.title.runtimeMinutes, minutes > 0 {
            // Minutes, as the title screen and Android show it.
            Text("\(minutes) min")
                .font(.caption)
                .foregroundStyle(Color.textSecondary)
                .monospacedDigit()
        }
    }
}

/// Where a title stands, as one line: the status with its icon.
private struct LibraryStatusLabel: View {
    let item: WatchlistItemResponse

    var body: some View {
        // Icon and label alongside the colour: status is never conveyed by
        // colour alone.
        Label {
            Text(item.status.style.label)
                .foregroundStyle(item.status.style.textColor)
        } icon: {
            Image(systemName: item.status.style.symbol)
                .foregroundStyle(item.status.style.color)
        }
        .font(.caption)
        .labelStyle(CompactLabelStyle())
    }
}

private extension TitleResponse {
    /// "Film · 2019" or "TV series · 2019", for a row with no progress to show.
    var kindAndYear: String {
        var parts: [String] = switch titleType {
        case .movie: [String(localized: "Film")]
        case .tvSeries: [String(localized: "TV series")]
        case .unknownDefaultOpenApi: []
        }
        if let date = releaseDate {
            parts.append(date.formatted(.dateTime.year()))
        }
        return parts.joined(separator: " · ")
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
            // Where they are, if a series is under way; the strip on the
            // poster shows how far. Otherwise the count.
            if let progress = item.progress, item.status != .completed || progress.hasNext {
                if let next = progress.nextPosition {
                    Text(next.short)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(Color.textSecondary)
                        .monospacedDigit()
                        .accessibilityLabel(next.spoken)
                } else {
                    Text("\(progress.watchedEpisodes) of \(progress.airedEpisodes) watched")
                        .font(.caption2)
                        .foregroundStyle(Color.textSecondary)
                        .monospacedDigit()
                }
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

extension WatchlistItemResponse {
    /// The episode progress a row draws: that of a series with something
    /// aired, unless it is Watched and nothing has aired since. A Watched
    /// series with a new episode shows it again (#401), in place of its check.
    /// Nil for a film.
    var openProgress: SeriesProgress? {
        guard let progress, progress.airedEpisodes > 0 else { return nil }
        if status == .completed, !progress.hasNext { return nil }
        return progress
    }
}

extension SeriesProgress {
    /// Whether the server named an episode to watch next.
    var hasNext: Bool { nextSeasonNumber != nil && nextEpisodeNumber != nil }

    /// Where somebody is in a series, as the episode Up Next offers (#289):
    /// "S2 E5" to read, "Up Next: season 2, episode 5" to hear. Nil when the
    /// server sent none (not being watched, caught up, or an older server).
    var nextPosition: (short: String, spoken: String)? {
        guard let season = nextSeasonNumber, let episode = nextEpisodeNumber else { return nil }
        return (
            String(localized: "S\(season) E\(episode)"),
            String(localized: "Up Next: season \(season), episode \(episode)")
        )
    }
}
