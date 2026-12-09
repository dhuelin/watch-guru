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
    /// Posters or rows, once chosen on this device; empty until then, so the
    /// screen keeps its own default (see `layout(for:)`).
    @AppStorage(CollectionLayout.searchKey) private var chosenLayout = ""

    var body: some View {
        Group {
            if let model {
                content(model)
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Search")
        .task {
            if model == nil {
                let fresh = SearchModel(client: session.client, offline: session.offline)
                model = fresh
                await fresh.loadTrending()
            }
        }
        .screenView(.search)
    }

    @ViewBuilder
    private func content(_ model: SearchModel) -> some View {
        @Bindable var model = model

        let shown = layout(for: model)
        Group {
            if let hits = model.visible.value, shown == .grid {
                grid(hits, model: model)
            } else if let hits = model.visible.value {
                List {
                    if !model.isSearching {
                        ShelfTitle("Trending this week")
                            .listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 0, trailing: 4))
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                    rows(hits, model: model)
                }
                .cardList(spacing: 6)
                // On an iPad, rows a readable width rather than 1,000pt long.
                .contentMargins(.horizontal, sizeClass == .regular ? ListWidth.regularMargin : 0, for: .scrollContent)
            } else {
                switch model.visible {
                case .loading:
                    SkeletonList()
                case .failed(let failure):
                    FailureView(failure: failure) { model.retry() }
                case .empty where !model.isSearching:
                    ContentUnavailableView(
                        "Search for something to watch",
                        systemImage: "magnifyingglass"
                    )
                case .empty:
                    ContentUnavailableView.search(text: model.query)
                default:
                    EmptyView()
                }
            }
        }
        .searchable(text: $model.query, prompt: "Search films and series")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                CollectionLayoutButton(layout: shown) { chosenLayout = $0.rawValue }
            }
        }
        // A provider title, never a bare number: a hit's id is TMDB's, and the
        // detail screen takes ours. ProviderTitleView turns one into the other.
        .navigationDestination(for: ProviderTitle.self) { title in
            ProviderTitleView(title: title)
        }
        .navigationDestination(item: $opened) { title in
            ProviderTitleView(title: title)
        }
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
    private func grid(_ hits: [SearchHit], model: SearchModel) -> some View {
        ScrollView {
            if !model.isSearching {
                ShelfTitle("Trending this week")
                    .padding(.horizontal)
            }
            LazyVGrid(columns: columns, alignment: .leading, spacing: sizeClass == .regular ? PosterGrid.spacing : 16) {
                ForEach(hits, id: \.providerId) { hit in
                    let alreadyAdded = hit.library != nil || model.added.contains(hit.providerId)
                    // The add control on the poster's corner, beside the
                    // link rather than inside it, so a tap on it adds instead
                    // of opening; 44pt, on a material so it reads on any art.
                    ZStack(alignment: .topTrailing) {
                        NavigationLink(value: ProviderTitle(hit)) {
                            PosterCell(url: hit.posterUrl.flatMap(URL.init(string:)), title: hit.title) {
                                if alreadyAdded {
                                    Text("In your library")
                                        .font(.caption)
                                        .foregroundStyle(.tint)
                                } else {
                                    Text(hit.subtitle)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                        .buttonStyle(.plain)

                        Group {
                            if alreadyAdded {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(.tint)
                                    .accessibilityHidden(true)
                            } else if model.adding.contains(hit.providerId) {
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
                                .accessibilityLabel("Add \(hit.title) to your library")
                            }
                        }
                        .frame(width: 44, height: 44)
                        .background(.regularMaterial, in: Circle())
                        .padding(4)
                    }
                }
            }
            .padding()
        }
        .background(Color.screenBackground)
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
        ForEach(hits, id: \.providerId) { hit in
            CardRow {
                // The server's entry covers anything added before this screen
                // opened, on this device or another; `added` covers what was added
                // since, without waiting for a reload.
                let alreadyAdded = hit.library != nil || model.added.contains(hit.providerId)
                SearchResultRow(
                    hit: hit,
                    alreadyAdded: alreadyAdded,
                    isAdding: model.adding.contains(hit.providerId),
                    open: { opened = ProviderTitle(hit) },
                    add: { Task { await model.addToLibrary(hit) } }
                )
                // The row pads itself, so the pressed tint reaches the card's
                // edges.
                .listRowInsets(EdgeInsets())
                // Kept as a shortcut beside the visible button. On its own it was
                // the only way to add from here, and nothing on screen said so.
                .swipeActions(edge: .trailing) {
                    if !alreadyAdded {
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
}

private struct SearchResultRow: View {
    let hit: SearchHit
    let alreadyAdded: Bool
    let isAdding: Bool
    let open: () -> Void
    let add: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: 0) {
            // Opening and adding side by side rather than one inside the
            // other, so each keeps its own tap and only the opening part
            // darkens under the finger.
            Button(action: open) {
                details
                    .padding(EdgeInsets(top: TitleRowMetrics.padding.top, leading: TitleRowMetrics.padding.leading,
                                        bottom: TitleRowMetrics.padding.bottom, trailing: 8))
            }
            .buttonStyle(PressableCardStyle())

            addControl
                .padding(.trailing, 4)
        }
    }

    private var details: some View {
        HStack(spacing: 12) {
            PosterView(url: hit.posterUrl.flatMap(URL.init(string:)), title: hit.title)
                .frame(width: TitleRowMetrics.posterWidth)

            // Three lines, always: the third holds its place when the title
            // is not in the library yet, so every result is the same height,
            // as in the Library's rows.
            VStack(alignment: .leading, spacing: TitleRowMetrics.lineSpacing) {
                Text(hit.title)
                    .font(.headline)
                    .lineLimit(typeSize.isAccessibilitySize ? 4 : 1)
                Text(hit.subtitle)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
                // Words as well as the check, which on its own reads as
                // "selected" as easily as "tracked".
                Text("In your library")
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
            .accessibilityLabel("Add \(hit.title) to your library")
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
