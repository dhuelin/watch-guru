import SwiftUI
import WatchGuruAPI

struct SearchView: View {

    @Environment(Session.self) private var session
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var model: SearchModel?
    /// The result a list row opened. A button rather than a link, so the card
    /// can show it is pressed (see `PressableCardStyle`).
    @State private var opened: ProviderTitle?
    /// Multi-select (#159). Kept by provider id with the hit itself, so a
    /// selection can be built across several searches ("Lost", then
    /// "Fringe") and marked in one go.
    @State private var selecting = false
    @State private var selection: [ProviderTitle: SearchHit] = [:]
    /// Bumped when a quick status lands, for the haptic.
    @State private var statusChanges = 0
    /// The question before a series is set to Watched (#415).
    @State private var watchedRequest: WatchedRequest?
    /// Posters or rows, once chosen on this device; empty until then, so the
    /// screen keeps its own default (see `layout(for:)`).
    @AppStorage(CollectionLayout.searchKey) private var chosenLayout = ""
    /// Pairs each card with the detail screen it zooms into (#221).
    @Namespace private var zoom
    /// Whether the open title came from its long-press preview, the one way
    /// in that zooms (#300).
    @State private var openedFromPreview = false
    /// Recent searches on this device, as JSON (#227).
    @AppStorage(RecentSearches.key) private var recentStore = ""
    /// Whether the search field is active, so cancelling it can reset the scope.
    @State private var searchPresented = false
    /// Whether the keyboard is up. The action bar steps aside while it is,
    /// or it shows through the glass search box above the keyboard (#355).
    @State private var keyboardShown = false

    var body: some View {
        Group {
            if let model {
                content(model)
            } else {
                ProgressView()
            }
        }
        // The large title stays, as in Photos and Mail; only its words change.
        .navigationTitle(selecting ? selectionTitle(selection.count) : String(localized: "Search"))
        .task {
            if model == nil {
                let fresh = SearchModel(client: session.client, offline: session.offline)
                model = fresh
                await fresh.loadTrending()
            }
        }
        .onChange(of: session.freshSearches) {
            endSelecting()
            opened = nil
            searchPresented = false
            model?.query = ""
            model?.scope = .all
        }
        .screenView(.search)
    }

    @ViewBuilder
    private func content(_ model: SearchModel) -> some View {
        @Bindable var model = model

        let shown = layout(for: model)
        // One scroll view in every state (#219), as in the Library. Loading,
        // content, failure and the empty message used to be separate views,
        // a skeleton List swapped for the real one, and the navigation bar
        // stayed tied to the scroll view that had gone: the large title
        // collapsed under a long press without the list moving, and the next
        // touch or push snapped the list by a row.
        Group {
            if shown == .grid {
                grid(model)
            } else {
                List {
                    if showsShelfTitle(model) {
                        ShelfTitle(model.scope == .anime ? "Popular anime" : "Trending this week")
                            .listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 0, trailing: 4))
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                    if let hits = model.visible.value {
                        rows(hits, model: model)
                    } else if case .loading = model.visible {
                        // One "Loading" for VoiceOver, not six.
                        ForEach(0..<6, id: \.self) { index in
                            CardRow {
                                SkeletonRow(showsPoster: true)
                                    .padding(TitleRowMetrics.padding)
                                    .listRowInsets(EdgeInsets())
                                    .accessibilityElement(children: .ignore)
                                    .accessibilityLabel(Text("Loading"))
                                    .accessibilityHidden(index > 0)
                            }
                        }
                    } else {
                        placeholder(model)
                            // Only Retry takes a tap, not the whole tall row.
                            .buttonStyle(.borderless)
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                }
                .cardList(spacing: 6)
                // Nothing to scroll while it loads; a failure or an empty
                // message can be taller than the screen at large text sizes.
                .scrollDisabled(isLoading(model))
                // On an iPad, rows a readable width rather than 1,000pt long.
                .contentMargins(.horizontal, sizeClass == .regular ? ListWidth.regularMargin : 0, for: .scrollContent)
            }
        }
        // A scroll through the results puts the keyboard away, as in Music
        // and Mail; the query and the scope bar stay.
        .scrollDismissesKeyboard(.immediately)
        .searchable(text: $model.query, isPresented: $searchPresented, prompt: "Search films and series")
        // The scope bar hides with the search; a scope left on would narrow
        // trending with nothing on screen saying why.
        .onChange(of: searchPresented) { _, presented in
            if !presented { model.scope = .all }
        }
        // All, Films or Series, shown while searching (#227).
        .searchScopes($model.scope, activation: .onSearchPresentation) {
            ForEach(SearchScope.allCases) { scope in
                Text(scope.label).tag(scope)
            }
        }
        // Recent searches while the box is empty, as in Music and TV.
        .searchSuggestions {
            if model.query.isEmpty {
                let recents = RecentSearches.load(recentStore)
                if !recents.isEmpty {
                    Section {
                        ForEach(recents, id: \.self) { recent in
                            Label(recent, systemImage: "clock.arrow.circlepath")
                                .searchCompletion(recent)
                        }
                        Button("Clear recent searches", role: .destructive) {
                            recentStore = ""
                        }
                    } header: {
                        Text("Recent")
                    }
                }
            }
        }
        .onSubmit(of: .search) { remember(model.query) }
        .toolbar {
            if selecting {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { endSelecting() }
                        .fontWeight(.semibold)
                }
            } else {
                ToolbarItem(placement: .topBarTrailing) {
                    CollectionLayoutButton(layout: shown) { chosenLayout = $0.rawValue }
                }
                if model.visible.value?.isEmpty == false {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Select") { selecting = true }
                    }
                }
            }
        }
        // The selection's actions take the tab bar's place, as in Photos.
        // Not during a search: on iOS 26 the search box lives in the tab bar
        // and the navigation bar (with Done) hides, so hiding the tab bar
        // too left no way to change the query or stop selecting (#355).
        .toolbar(selecting && !searchPresented ? .hidden : .automatic, for: .tabBar)
        .safeAreaInset(edge: .bottom) {
            if selecting && !keyboardShown {
                SelectionActionBar(
                    count: selection.count,
                    set: { status in apply(status, to: Array(selection.values), model: model) },
                    // Done in reach while the navigation bar is hidden.
                    done: searchPresented ? { endSelecting() } : nil
                )
            }
        }
        // Selecting is done with the results, not the keyboard: it goes,
        // so the action bar and the whole list show, as in Photos. The
        // search itself stays, so the selection can still grow from another
        // query with a tap in the box.
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
            keyboardShown = true
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
            keyboardShown = false
        }
        .onChange(of: selecting) { _, isSelecting in
            if isSelecting { dismissKeyboard() }
        }
        .animation(.snappy(duration: 0.2), value: selecting)
        .animation(.snappy(duration: 0.2), value: keyboardShown)
        .sensoryFeedback(.success, trigger: statusChanges)
        .asksBeforeWatched($watchedRequest)
        // A refused add or quick status (#367): the row has gone back, and
        // this says why, so the user knows to try again.
        .alert(
            Text(verbatim: model.actionFailure?.message ?? ""),
            isPresented: Binding(get: { model.actionFailure != nil }, set: { if !$0 { model.actionFailure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        // A provider title, never a bare number: a hit's id is TMDB's, and the
        // detail screen takes ours. ProviderTitleView turns one into the other.
        // A tap slides the title in, so it can be swiped back from anywhere
        // as in Notes; only the long-press preview zooms into it (#300).
        .navigationDestination(for: ProviderTitle.self) { title in
            ProviderTitleView(title: title)
                // Opening a result counts as a search worth remembering.
                .onAppear {
                    remember(model.query)
                    model.opened(title)
                }
        }
        // A title somebody shared (#466), from its page on the web. Taken at
        // once, so the same link tapped again later is a new one.
        .onChange(of: DeepLinks.shared.pendingSharedTitle, initial: true) { _, title in
            guard let title else { return }
            DeepLinks.shared.pendingSharedTitle = nil
            openedFromPreview = false
            opened = title
        }
        .navigationDestination(item: $opened) { title in
            ProviderTitleView(title: title)
                // A link can replace the title that is open (#466): a new
                // screen then, not one still showing the last title.
                .id(title)
                .zoomTransition(from: title, in: zoom, enabled: openedFromPreview)
                .onAppear {
                    remember(model.query)
                    model.opened(title)
                }
        }
    }

    /// Puts a search at the top of the recent list (#227).
    private func remember(_ query: String) {
        let updated = RecentSearches.adding(query, to: RecentSearches.load(recentStore))
        recentStore = RecentSearches.encode(updated)
    }

    /// The layout chosen on this device, or until one is: trending as a
    /// shelf of posters at every width -- nobody is scanning it for a name
    /// they typed, so the artwork leads -- and results for a query as rows on
    /// a phone, where the year and rating beside each name are what tells two
    /// matches apart.
    private func layout(for model: SearchModel) -> CollectionLayout {
        if let chosen = CollectionLayout(rawValue: chosenLayout) { return chosen }
        return sizeClass == .regular || !model.isSearching ? .grid : .list
    }

    /// Results and the trending shelf as a grid of posters,
    /// each with the same add control the rows have, under the poster rather
    /// than inside the link so a tap on it adds instead of opening.
    private func grid(_ model: SearchModel) -> some View {
        ScrollView {
            if showsShelfTitle(model) {
                ShelfTitle(model.scope == .anime ? "Popular anime" : "Trending this week")
                    .padding(.horizontal)
            }
            if let hits = model.visible.value {
                posters(hits, model: model)
            } else if case .loading = model.visible {
                ProgressView()
                    .frame(maxWidth: .infinity)
                    .padding(.top, 80)
            } else {
                placeholder(model)
            }
        }
        .scrollDisabled(isLoading(model))
        .background(Color.screenBackground)
    }

    private func isLoading(_ model: SearchModel) -> Bool {
        if case .loading = model.visible { return true }
        return false
    }

    /// The trending shelf's heading, over trending and its skeleton; not over
    /// a failure or an empty message, which say what they are themselves.
    private func showsShelfTitle(_ model: SearchModel) -> Bool {
        !model.isSearching && (isLoading(model) || model.visible.value != nil)
    }

    /// What the screen says when there is no list to show: why, and what
    /// to do. A row of the one scroll view rather than a screen of its own
    /// (#219), so it fills most of the screen's height.
    @ViewBuilder
    private func placeholder(_ model: SearchModel) -> some View {
        // At least most of the screen, so the message sits in its middle;
        // taller where large text needs it.
        ZStack {
            Color.clear
                .containerRelativeFrame(.vertical) { height, _ in height * 0.7 }
            switch model.visible {
            case .failed(let failure):
                FailureView(failure: failure) { model.retry() }
            case .empty where !model.isSearching:
                ContentUnavailableView(
                    "Search for something to watch",
                    systemImage: "magnifyingglass"
                )
            case .empty where model.scope == .anime:
                ContentUnavailableView(
                    "No anime for “\(model.query)”",
                    systemImage: "magnifyingglass"
                )
            case .empty:
                ContentUnavailableView.search(text: model.query)
            default:
                EmptyView()
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func posters(_ hits: [SearchHit], model: SearchModel) -> some View {
        LazyVGrid(columns: columns, alignment: .leading, spacing: sizeClass == .regular ? PosterGrid.spacing : 16) {
            ForEach(hits, id: \.providerTitle) { hit in
                let alreadyAdded = model.isInLibrary(hit)
                let caption = PosterCell(url: hit.posterUrl.flatMap(URL.init(string:)), title: hit.title) {
                    if alreadyAdded {
                        Text(libraryCaption(model.quickStatus(of: hit)))
                            .font(.caption)
                            .foregroundStyle(.tint)
                    } else {
                        Text(hit.subtitle)
                            .font(.caption)
                            .foregroundStyle(Color.textSecondary)
                    }
                }
                // The add control on the poster's corner, beside the
                // link rather than inside it, so a tap on it adds instead
                // of opening; 44pt, on a material so it reads on any art.
                ZStack(alignment: .topTrailing) {
                    if selecting {
                        Button {
                            toggle(hit)
                        } label: {
                            caption
                                .overlay(alignment: .topLeading) {
                                    SelectionMark(isSelected: selection[hit.providerTitle] != nil, onArtwork: true)
                                        .padding(6)
                                }
                        }
                        .buttonStyle(.plain)
                    } else {
                        NavigationLink(value: ProviderTitle(hit)) {
                            caption
                        }
                        .buttonStyle(.plain)
                    }

                    // No add control while selecting: a tap there would add
                    // one title instead of ticking it.
                    if !selecting {
                        Group {
                            if alreadyAdded {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(.tint)
                                    .accessibilityHidden(true)
                            } else if model.adding.contains(hit.providerTitle) {
                                ProgressView()
                            } else {
                                Button {
                                    Task { await model.addToLibrary(hit) }
                                } label: {
                                    Image(systemName: "plus")
                                        .font(.system(size: 16, weight: .bold))
                                        .frame(width: 44, height: 44)
                                        .contentShape(Circle())
                                }
                                .buttonStyle(.plain)
                                .foregroundStyle(.tint)
                                .accessibilityLabel("Add \(hit.title) to your Watchlist")
                            }
                        }
                        .frame(width: 44, height: 44)
                        // Reacts to the touch only while it is the add button, not
                        // the tick or the spinner in its place.
                        .floatingGlass(in: Circle(), interactive: !alreadyAdded && !model.adding.contains(hit.providerTitle))
                        .padding(4)
                    }
                }
                .zoomSource(id: ProviderTitle(hit), in: zoom)
                .modifier(itemMenu(hit, model: model, cornerRadius: TitleContextMenuMetrics.posterCornerRadius))
                .modifier(itemAccessibility(hit, model: model))
            }
        }
        .padding()
    }

    /// Three columns on a phone, two at accessibility text sizes; the
    /// adaptive grid on an iPad.
    private var columns: [GridItem] {
        if sizeClass == .regular { return PosterGrid.columns }
        let count = typeSize.isAccessibilitySize ? 2 : 3
        return Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: count)
    }

    /// One row builder for both lists, so a result and a trending row are the
    /// same thing -- including the swipe that adds it.
    @ViewBuilder
    private func rows(_ hits: [SearchHit], model: SearchModel) -> some View {
        ForEach(hits, id: \.providerTitle) { hit in
            CardRow {
                // The server's entry covers anything added before this screen
                // opened, on this device or another; `added` covers what was added
                // since, without waiting for a reload.
                let alreadyAdded = model.isInLibrary(hit)
                SearchResultRow(
                    hit: hit,
                    alreadyAdded: alreadyAdded,
                    libraryCaption: libraryCaption(model.quickStatus(of: hit)),
                    isAdding: model.adding.contains(hit.providerTitle),
                    selectionMark: selecting ? selection[hit.providerTitle] != nil : nil,
                    open: { if selecting { toggle(hit) } else { openedFromPreview = false; opened = ProviderTitle(hit) } },
                    add: { Task { await model.addToLibrary(hit) } }
                )
                // The row pads itself, so the pressed tint reaches the card's
                // edges.
                .listRowInsets(EdgeInsets())
                .zoomSource(id: ProviderTitle(hit), in: zoom)
                .modifier(itemMenu(hit, model: model))
                .modifier(itemAccessibility(hit, model: model))
                // Kept as a shortcut beside the visible button. On its own it was
                // the only way to add from here, and nothing on screen said so.
                .swipeActions(edge: .trailing) {
                    if !alreadyAdded && !selecting {
                        Button {
                            Task { await model.addToLibrary(hit) }
                        } label: {
                            Label("Add", systemImage: "plus")
                        }
                        .tint(.accentColor)
                    }
                }
            }
        }
    }

    // MARK: - Quick status and selection (#159)

    /// "Watched", "On your Watchlist", or "In your library" for any other
    /// status.
    private func libraryCaption(_ status: QuickStatus?) -> LocalizedStringKey {
        switch status {
        case .watched: "Watched"
        case .watchlist: "On your Watchlist"
        case nil: "In your library"
        }
    }

    /// A long press on a result: its preview, the two quick statuses, and
    /// Select.
    private func itemMenu(_ hit: SearchHit, model: SearchModel, cornerRadius: CGFloat = TitleContextMenuMetrics.cardCornerRadius) -> some ViewModifier {
        TitleContextMenu(isEnabled: !selecting, cornerRadius: cornerRadius) {
            let statuses = quickStatusMenuItems(
                current: model.quickStatus(of: hit), isSeries: hit.titleType == .tvSeries
            ) { status in
                apply(status, to: [hit], model: model)
            }
            return statuses + [
                TitleMenuItem(title: String(localized: "Select"), systemImage: "checkmark.circle") {
                    selection = [hit.providerTitle: hit]
                    selecting = true
                },
            ]
        } open: {
            openedFromPreview = true
            opened = ProviderTitle(hit)
        } preview: {
            TitlePreviewCard(
                posterURL: hit.posterUrl.flatMap(URL.init(string:)),
                title: hit.title,
                subtitle: hit.subtitle,
                overview: hit.overview
            )
        }
    }

    private func itemAccessibility(_ hit: SearchHit, model: SearchModel) -> some ViewModifier {
        QuickStatusAccessibility(
            isSelecting: selecting,
            isSelected: selection[hit.providerTitle] != nil,
            isSeries: hit.titleType == .tvSeries,
            current: model.quickStatus(of: hit),
            set: { apply($0, to: [hit], model: model) },
            select: {
                selection = [hit.providerTitle: hit]
                selecting = true
            }
        )
    }

    private func toggle(_ hit: SearchHit) {
        if selection[hit.providerTitle] != nil {
            selection[hit.providerTitle] = nil
        } else {
            selection[hit.providerTitle] = hit
        }
    }

    /// Ends editing in the search field without cancelling the search.
    /// `searchFocused` would do it, but needs iOS 18.
    private func dismissKeyboard() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }

    private func endSelecting() {
        selecting = false
        selection = [:]
    }

    /// Asks first where a series would lose its place (#415). A selection
    /// stays until that is answered.
    private func apply(_ status: QuickStatus, to hits: [SearchHit], model: SearchModel) {
        guard status == .watched,
              let question = WatchedQuestion.about(hits, status: { model.knownStatus(of: $0) }) else {
            set(status, on: hits, model: model)
            return
        }
        watchedRequest = WatchedRequest(question: question) { set(status, on: hits, model: model) }
    }

    private func set(_ status: QuickStatus, on hits: [SearchHit], model: SearchModel) {
        endSelecting()
        guard !hits.isEmpty else { return }
        Task {
            if await model.setStatus(status, hits: hits) { statusChanges += 1 }
            // The Library and Up Next pick the change up on their next look.
            session.watchRevision += 1
        }
    }
}

private struct SearchResultRow: View {
    let hit: SearchHit
    let alreadyAdded: Bool
    /// What the third line says when the title is in the library.
    let libraryCaption: LocalizedStringKey
    let isAdding: Bool
    /// Nil when not selecting; otherwise whether this row is ticked.
    let selectionMark: Bool?
    let open: () -> Void
    let add: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: 0) {
            // Opening and adding side by side rather than one inside the
            // other, so each keeps its own tap and only the opening part
            // darkens under the finger.
            Button(action: open) {
                HStack(spacing: 12) {
                    if let selectionMark {
                        SelectionMark(isSelected: selectionMark)
                    }
                    details
                }
                .padding(EdgeInsets(top: TitleRowMetrics.padding.top, leading: TitleRowMetrics.padding.leading,
                                    bottom: TitleRowMetrics.padding.bottom, trailing: 8))
            }
            .buttonStyle(PressableCardStyle())

            if selectionMark == nil {
                addControl
                    .padding(.trailing, 4)
            }
        }
    }

    private var details: some View {
        HStack(spacing: 12) {
            PosterView(url: hit.posterUrl.flatMap(URL.init(string:)), title: hit.title)
                .frame(width: TitleRowMetrics.posterWidth)
                .zoomArtwork()

            // Three lines, always: the third holds its place when the title
            // is not in the library yet, so every result is the same height,
            // as in the Library's rows.
            VStack(alignment: .leading, spacing: TitleRowMetrics.lineSpacing) {
                Text(hit.title)
                    .font(.headline)
                    .lineLimit(typeSize.isAccessibilitySize ? 4 : 1)
                Text(hit.subtitle)
                    .font(.subheadline)
                    .foregroundStyle(Color.textSecondary)
                    .monospacedDigit()
                    .lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
                // Words as well as the check, which on its own reads as
                // "selected" as easily as "tracked".
                Text(libraryCaption)
                    .font(.caption)
                    .foregroundStyle(.tint)
                    .opacity(alreadyAdded ? 1 : 0)
                    .accessibilityHidden(!alreadyAdded)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder
    private var addControl: some View {
        // The button becomes the confirmation in the same place, so the
        // row says what the tap did without moving anything under the
        // finger.
        if alreadyAdded {
            Image(systemName: "checkmark.circle.fill")
                .font(.title2)
                .foregroundStyle(.tint)
                .frame(minWidth: 44, minHeight: 44)
                .accessibilityLabel("Already in your library")
        } else {
            Button(action: add) {
                Image(systemName: "plus.circle")
                    .font(.title2)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            // Borderless, or a tap anywhere on the row would press it as
            // well as opening the title: a List hands the whole row to a
            // default-styled button.
            .buttonStyle(.borderless)
            .disabled(isAdding)
            .accessibilityLabel("Add \(hit.title) to your Watchlist")
        }
    }
}

private extension SearchHit {
    /// Type, year and TMDB rating, the line under a result's name.
    var subtitle: String {
        // Looked up, not a literal: this is joined into a String and handed
        // to Text in a variable, which does not localise. "TV series" rather
        // than "Series" so the key cannot collide with the history filter's
        // plural category — one title is a Serie, the category is Serien.
        var parts: [String] = [
            titleType == .movie
                ? String(localized: "Film")
                : String(localized: "TV series")
        ]
        if let date = releaseDate {
            parts.append(date.formatted(.dateTime.year()))
        }
        // A null rating is omitted rather than shown as 0.0: most titles
        // genuinely have no rating yet.
        // Named as TMDB's, as on the detail screen: a bare number beside a
        // title could be anyone's opinion, including the user's own.
        if let rating = providerRating {
            let figure = rating.formatted(.number.precision(.fractionLength(1)))
            parts.append(String(localized: "TMDB \(figure)"))
        }
        return parts.joined(separator: " · ")
    }
}
