import SwiftUI
import UIKit
import WatchGuruAPI

/// Four poster slots on the profile: the titles the user says stand for
/// their taste. A filled slot opens its title; an empty one, or Edit, opens
/// the picker.
struct FavouriteFourRow: View {
    let favourites: [FavouriteTitleResponse]
    let open: (Int64) -> Void
    let edit: () -> Void

    var body: some View {
        HStack(spacing: 8) {
            ForEach(0..<4, id: \.self) { index in
                if index < favourites.count {
                    let favourite = favourites[index]
                    Button { open(favourite.titleId) } label: {
                        PosterView(url: favourite.posterUrl.flatMap(URL.init(string:)), title: favourite.title)
                            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(verbatim: favourite.title))
                    .accessibilityHint(Text("Opens the title"))
                } else {
                    Button(action: edit) {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .strokeBorder(Color.controlOutline, style: StrokeStyle(lineWidth: 1.5, dash: [5, 4]))
                            .aspectRatio(2.0 / 3.0, contentMode: .fit)
                            .overlay {
                                Image(systemName: "plus")
                                    .font(.title3.weight(.semibold))
                                    .foregroundStyle(Color.textSecondary)
                            }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text("Add a favourite"))
                }
            }
        }
        .frame(maxWidth: .infinity)
    }
}

/// Shares the favourite four as a story-sized card (#257). Shown once there
/// is at least one; the posters are fetched before the card is drawn.
struct FavouritesShareButton: View {
    let favourites: [FavouriteTitleResponse]

    var body: some View {
        if !favourites.isEmpty {
            let shown = Array(favourites.prefix(4))
            ShareCardLink(kind: .favourites, message: String(localized: "My favourite four, on Watch Guru."), make: {
                await FavouritesShareCard.png(favourites: shown)
            }) {
                Label("Share favourite four", systemImage: "square.and.arrow.up")
                    .labelStyle(.iconOnly)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .font(.subheadline.weight(.semibold))
        }
    }
}

/// The favourite four as a 2 x 2 wall of posters with their names.
private struct FavouritesShareCard: View {
    let favourites: [FavouriteTitleResponse]
    let posters: [Int64: UIImage]

    /// Fetches the posters side by side, then draws the card.
    @MainActor
    static func png(favourites: [FavouriteTitleResponse]) async -> Data? {
        var posters: [Int64: UIImage] = [:]
        await withTaskGroup(of: (Int64, UIImage?).self) { group in
            for favourite in favourites {
                let id = favourite.titleId
                let url = favourite.posterUrl
                group.addTask { (id, await ShareCardRenderer.poster(url)) }
            }
            for await (id, poster) in group {
                posters[id] = poster
            }
        }
        return render(favourites: favourites, posters: posters)
    }

    @MainActor
    private static func render(favourites: [FavouriteTitleResponse], posters: [Int64: UIImage]) -> Data? {
        ShareCardRenderer.png(of: FavouritesShareCard(favourites: favourites, posters: posters))
    }

    var body: some View {
        ShareCardCanvas {
            VStack(alignment: .leading, spacing: 18) {
                // "My", not the profile's "Your": the sharer is speaking.
                Text("My favourite four")
                    .font(.system(size: 30, weight: .heavy))
                // Grid, not LazyVGrid: ImageRenderer draws one pass and a
                // lazy container may not have made its cells yet.
                let shown = Array(favourites.prefix(4))
                Grid(horizontalSpacing: 14, verticalSpacing: 14) {
                    ForEach(0..<2, id: \.self) { row in
                        GridRow {
                            ForEach(0..<2, id: \.self) { column in
                                let index = row * 2 + column
                                if index < shown.count {
                                    cell(shown[index])
                                } else {
                                    Color.clear.frame(width: Self.cellWidth, height: 1)
                                }
                            }
                        }
                    }
                }
                .frame(maxWidth: .infinity)
            }
        }
    }

    /// Fixed, so one or two favourites keep the size four would have.
    private static let cellWidth: CGFloat = 136

    private func cell(_ favourite: FavouriteTitleResponse) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            ShareCardPoster(image: posters[favourite.titleId], title: favourite.title)
            Text(verbatim: favourite.title)
                .font(.system(size: 14, weight: .semibold))
                .lineLimit(1)
        }
        .frame(width: Self.cellWidth)
    }
}

/// Picks, orders and removes the favourite four, from the titles in the
/// library: that is where somebody's favourites already are, and every one of
/// them is a title the server knows.
struct FavouritesEditor: View {
    let initial: [FavouriteTitleResponse]
    let saved: ([FavouriteTitleResponse]) -> Void

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var chosen: [Choice] = []
    @State private var library: ViewState<[Choice]> = .loading
    @State private var query = ""
    @State private var saving = false
    @State private var failed = false

    private static let pageSize = 100
    private static let maxPages = 20

    /// Release dates arrive as midnight UTC; read in UTC, a 1 January
    /// release stays in its own year west of Greenwich.
    private static let utc: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")! // not copy
        return calendar
    }()

    /// A title as the editor handles it, whichever list it came from.
    struct Choice: Identifiable, Hashable {
        let id: Int64
        let title: String
        let posterUrl: String?
        let year: Int?
    }

    var body: some View {
        List {
            Section {
                if chosen.isEmpty {
                    Text("Pick up to four titles from your library.")
                        .foregroundStyle(Color.textSecondary)
                }
                ForEach(chosen) { choice in
                    row(choice)
                }
                .onMove { chosen.move(fromOffsets: $0, toOffset: $1) }
                .onDelete { chosen.remove(atOffsets: $0) }
            } header: {
                Text("Your four")
            } footer: {
                Text("Drag to change the order.")
            }

            Section("From your library") {
                switch library {
                case .content(let all), .refreshing(let all):
                    let shown = filtered(all)
                    if shown.isEmpty {
                        Text("Nothing in your library matches.").foregroundStyle(Color.textSecondary)
                    }
                    ForEach(shown) { choice in
                        let picked = chosen.contains { $0.id == choice.id }
                        Button {
                            toggle(choice)
                        } label: {
                            HStack {
                                row(choice)
                                Spacer()
                                Image(systemName: picked ? "checkmark.circle.fill" : "plus.circle")
                                    .font(.title3)
                                    .foregroundStyle(picked ? Color.accentColor : .textSecondary)
                                    .accessibilityHidden(true)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(!picked && chosen.count >= 4)
                        .accessibilityAddTraits(picked ? .isSelected : [])
                    }
                case .loading:
                    ProgressView().frame(maxWidth: .infinity)
                case .failed(let failure):
                    FailureView(failure: failure) { Task { await loadLibrary() } }
                case .empty:
                    Text("Your library is empty. Add titles first, then pick your favourites.")
                        .foregroundStyle(Color.textSecondary)
                }
            }
        }
        .environment(\.editMode, .constant(.active))
        .searchable(text: $query, prompt: "Search your library")
        .navigationTitle("Favourite four")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                if saving {
                    ProgressView()
                } else {
                    Button("Save") { Task { await save() } }
                }
            }
        }
        .alert("Couldn't save your favourites", isPresented: $failed) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Your favourites are unchanged. Please try again.")
        }
        .task {
            chosen = initial.map { Choice(id: $0.titleId, title: $0.title, posterUrl: $0.posterUrl, year: $0.year) }
            await loadLibrary()
        }
    }

    private func row(_ choice: Choice) -> some View {
        HStack(spacing: 12) {
            PosterView(url: choice.posterUrl.flatMap(URL.init(string:)), title: choice.title)
                .frame(width: 34)
                .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(choice.title).lineLimit(2)
                if let year = choice.year {
                    Text(verbatim: String(year)).font(.footnote).foregroundStyle(Color.textSecondary)
                }
            }
        }
    }

    private func filtered(_ all: [Choice]) -> [Choice] {
        let needle = query.trimmingCharacters(in: .whitespaces)
        guard !needle.isEmpty else { return all }
        return all.filter { $0.title.localizedCaseInsensitiveContains(needle) }
    }

    private func toggle(_ choice: Choice) {
        if let index = chosen.firstIndex(where: { $0.id == choice.id }) {
            chosen.remove(at: index)
        } else if chosen.count < 4 {
            chosen.append(choice)
        }
    }

    private func loadLibrary() async {
        do {
            // Every page, not only the first: search filters what is loaded,
            // so a title on page three would otherwise look missing.
            var items: [WatchlistItemResponse] = []
            for page in 0..<Self.maxPages {
                let batch = try await session.client.library(page: page, size: Self.pageSize)
                items += batch
                if batch.count < Self.pageSize { break }
            }
            var seen = Set<Int64>()
            let choices = items
                .sorted { $0.title.primaryTitle.localizedCaseInsensitiveCompare($1.title.primaryTitle) == .orderedAscending }
                .compactMap { item -> Choice? in
                    guard seen.insert(item.title.id).inserted else { return nil }
                    let date = item.title.releaseDate
                    return Choice(
                        id: item.title.id,
                        title: item.title.primaryTitle,
                        posterUrl: item.title.posterUrl,
                        year: date.map { Self.utc.component(.year, from: $0) })
                }
            library = choices.isEmpty ? .empty : .content(choices)
        } catch {
            library = .failed(error)
        }
    }

    private func save() async {
        saving = true
        defer { saving = false }
        do {
            let result = try await session.client.setFavourites(chosen.map(\.id))
            saved(result)
            dismiss()
        } catch {
            failed = true
        }
    }
}
