import SwiftUI
import WatchGuruAPI

/// The user's custom lists (#256), as Music lists its playlists: artwork,
/// name and how many titles, newest change first, and a + to make one.
struct ListsView: View {

    @Environment(Session.self) private var session
    @State private var model: ListsModel?
    @State private var creating = false
    /// A list just made, opened as soon as its sheet closes.
    @State private var opened: ListRoute?
    @State private var pendingDeletion: ListSummaryResponse?

    var body: some View {
        Group {
            if let model {
                content(model)
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Lists")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button { creating = true } label: {
                    Label("New list", systemImage: "plus")
                }
            }
        }
        .sheet(isPresented: $creating) {
            ListEditorView(existing: nil) { made in
                opened = ListRoute(id: made.id, name: made.name)
                Task { await model?.load() }
            }
        }
        .navigationDestination(item: $opened) { route in
            ListDetailView(route: route)
        }
        // Again on every return, so a list renamed, emptied or deleted on its
        // own screen shows as it is now.
        .task {
            if let model {
                await model.load()
            } else {
                let created = ListsModel(client: session.client)
                model = created
                await created.load()
            }
        }
    }

    @ViewBuilder
    private func content(_ model: ListsModel) -> some View {
        Group {
            switch model.state {
            case .loading:
                SkeletonList(style: .plain)
            case .failed(let failure):
                FailureView(failure: failure) { Task { await model.load() } }
            case .empty:
                ContentUnavailableView {
                    Label("No lists yet", systemImage: "list.bullet.rectangle.portrait")
                } description: {
                    Text("Gather titles for a mood, a season or a friend. Make as many lists as you like.")
                } actions: {
                    Button("New list") { creating = true }
                        .buttonStyle(.bordered)
                }
            case .content(let lists), .refreshing(let lists):
                List(lists, id: \.id) { list in
                    // Every link on the lists' screens names its screen: a
                    // link by value did nothing here (#717), where Library
                    // pushed this screen the same way.
                    NavigationLink {
                        ListDetailView(route: ListRoute(id: list.id, name: list.name))
                    } label: {
                        ListSummaryRow(list: list)
                    }
                    .contextMenu {
                        Button("Delete list", systemImage: "trash", role: .destructive) {
                            pendingDeletion = list
                        }
                    }
                    .swipeActions {
                        Button("Delete", systemImage: "trash", role: .destructive) {
                            pendingDeletion = list
                        }
                        .tint(Color.negativeFill)
                    }
                }
                .listStyle(.plain)
                .screenBackground()
            }
        }
        .pullToRefresh { await model.load() }
        // Deleting takes every title and note on the list along, so it asks.
        .confirmationDialog(
            pendingDeletion.map { String(localized: "Delete \($0.name)?") } ?? "",
            isPresented: Binding(get: { pendingDeletion != nil }, set: { if !$0 { pendingDeletion = nil } }),
            titleVisibility: .visible,
            presenting: pendingDeletion
        ) { list in
            Button("Delete list", role: .destructive) {
                Task { await model.delete(list) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("The titles stay in your library.")
        }
        .alert(
            model.failure?.title ?? "",
            isPresented: Binding(get: { model.failure != nil }, set: { if !$0 { model.failure = nil } }),
            presenting: model.failure
        ) { _ in
            Button("OK", role: .cancel) {}
        } message: { failure in
            Text(failure.message)
        }
    }
}

/// A list in the overview and in "Add to list": its posters, name and size.
struct ListSummaryRow: View {
    let list: ListSummaryResponse

    var body: some View {
        HStack(spacing: 14) {
            ListArtwork(posterURLs: list.posterUrls.compactMap(URL.init(string:)), name: list.name)
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: list.name)
                    .font(.body.weight(.semibold))
                    .lineLimit(2)
                Text("\(list.itemCount) titles")
                    .font(.subheadline)
                    .foregroundStyle(Color.textSecondary)
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}

/// Up to three posters fanned out, the way a stack of DVDs looks on a shelf;
/// a list with none shows its symbol instead.
struct ListArtwork: View {
    let posterURLs: [URL]
    let name: String

    private static let posterWidth: CGFloat = 44

    var body: some View {
        ZStack(alignment: .leading) {
            if posterURLs.isEmpty {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .fill(.quaternary)
                    .frame(width: Self.posterWidth, height: Self.posterWidth / Artwork.posterAspectRatio)
                    .overlay {
                        Image(systemName: "list.bullet.rectangle.portrait")
                            .font(.title3)
                            .foregroundStyle(Color.textSecondary)
                    }
            } else {
                // Back to front, so the first title is on top.
                ForEach(Array(posterURLs.prefix(3).enumerated()).reversed(), id: \.offset) { pair in
                    let index = pair.offset
                    PosterView(url: pair.element, title: name)
                        .frame(width: Self.posterWidth)
                        .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: 6, style: .continuous)
                                .strokeBorder(Color.screenBackground, lineWidth: 1)
                        }
                        .scaleEffect(1 - CGFloat(index) * 0.1, anchor: .trailing)
                        .offset(x: CGFloat(index) * 10)
                }
            }
        }
        .frame(width: Self.posterWidth + 20, alignment: .leading)
        .accessibilityHidden(true)
    }
}
