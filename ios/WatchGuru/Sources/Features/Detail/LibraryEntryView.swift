import SwiftUI
import WatchGuruAPI

/// What the user has recorded about this title.
///
/// The detail screen could not previously say whether a title was in the
/// library at all, let alone add it — which became a dead end the moment the
/// search tab started showing people things they had not gone looking for.
///
/// Rating lives here rather than on a history entry because it is an opinion
/// about the thing, not about one viewing of it: rewatching a film does not
/// give you a second opinion of it, it gives you the same one again.
struct LibraryEntryView: View {

    let title: TitleResponse
    /// Whether an add is on its way: nothing to change yet, since the server
    /// gives the entry the id a status or a rating is written to.
    let adding: TitleDetailModel.Adding
    /// How many episodes "Watched" would tick (#168): none for a film.
    let episodesLeft: Int?
    let add: () -> Void
    let setStatus: (Int64, UpdateWatchlistItem.Status) -> Void
    let setRating: (Int64, Int?) -> Void
    let remove: (Int64) -> Void

    @State private var confirmingRemoval = false
    @State private var watchedRequest: WatchedRequest?

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Your library").font(.headline)

            if let entry = title.library {
                Picker("Status", selection: statusBinding(entry)) {
                    ForEach(Self.statuses, id: \.self) { status in
                        Text(Self.label(for: status)).tag(status)
                    }
                    // A status the server learned about after this build
                    // (#438): shown, or the menu would be blank.
                    if entry.status == .unknownDefaultOpenApi {
                        Text(Self.label(for: .unknownDefaultOpenApi)).tag(UpdateWatchlistItem.Status.unknownDefaultOpenApi)
                    }
                }
                .pickerStyle(.menu)
                .asksBeforeWatched($watchedRequest)

                // As on the sheet after a mark: one way to rate, everywhere.
                RatingBlock(
                    title: "Your rating", rating: entry.rating.map { Int($0.rounded()) }, isBusy: false
                ) { setRating(entry.itemId, $0) }
                .padding(.top, 6)

                // Last in the section rather than between the two controls
                // people use most, and behind a question: a destructive link
                // squeezed between the rating and the progress bar was one
                // mis-tap from losing both.
                Button("Remove from library", role: .destructive) { confirmingRemoval = true }
                    .buttonStyle(.borderless)
                    .font(.subheadline)
                    .padding(.top, 8)
                    .confirmationDialog(
                        String(localized: "Remove \(title.primaryTitle) from your library?"),
                        isPresented: $confirmingRemoval,
                        titleVisibility: .visible
                    ) {
                        Button("Remove from library", role: .destructive) { remove(entry.itemId) }
                        Button("Cancel", role: .cancel) {}
                    } message: {
                        Text("Its status and your rating go with it. Your viewing history is kept.")
                    }
            } else if adding != .no {
                // Where a plain add goes, said with the tap (#414).
                Label("Watchlist", systemImage: "checkmark")
                    .font(.subheadline.weight(.semibold))
                if adding == .waiting {
                    Text("Saved. It will be sent when you are back online.")
                        .font(.footnote)
                        .foregroundStyle(Color.textSecondary)
                }
            } else {
                Text("You are not tracking this yet.")
                    .font(.footnote)
                    .foregroundStyle(Color.textSecondary)
                Button("Add to Watchlist", action: add)
                    .prominentAction()
            }
        }
    }

    private func statusBinding(_ entry: LibraryEntry) -> Binding<UpdateWatchlistItem.Status> {
        Binding(
            get: { UpdateWatchlistItem.Status(rawValue: entry.status.rawValue) ?? .watchlist },
            set: { status in
                // The menu shows what the entry says, so Cancel needs nothing.
                // Asked without a number while that is not known.
                guard status == .completed, episodesLeft.map({ $0 > 1 }) ?? true else {
                    setStatus(entry.itemId, status)
                    return
                }
                watchedRequest = WatchedRequest(
                    question: WatchedQuestion(titles: 1, name: title.primaryTitle, episodes: episodesLeft)
                ) { setStatus(entry.itemId, status) }
            }
        )
    }

    /// In the order somebody moves through them, not the order the enum
    /// declares.
    static let statuses: [UpdateWatchlistItem.Status] = [
        .watchlist, .watching, .completed, .onHold, .dropped,
    ]

    static func label(for status: UpdateWatchlistItem.Status) -> String {
        switch status {
        case .watchlist: String(localized: "Watchlist")
        case .watching: String(localized: "Watching")
        case .completed: String(localized: "Watched")
        case .onHold: String(localized: "On hold")
        case .dropped: String(localized: "Dropped")
        case .unknownDefaultOpenApi: String(localized: "In your library")
        }
    }
}
