import Foundation
import SwiftUI
import Observation
import WatchGuruAPI

@Observable
@MainActor
final class LibraryModel {

    private(set) var state: ViewState<[WatchlistItemResponse]> = .loading
    /// A status change or removal the server refused (#367): the rows go
    /// back, and this says why, once per batch.
    var actionFailure: APIFailure?
    var filter: WatchlistControllerAPI.Status_listWatchlist? {
        didSet {
            guard filter != oldValue else { return }
            // The read for the chip just left stops here: for a large
            // library it is several requests nobody is waiting for.
            filterLoad?.cancel()
            filterLoad = Task { await load() }
        }
    }

    @ObservationIgnored private var filterLoad: Task<Void, Never>?

    private let client: WatchGuruClient
    private let offline: OfflineClient

    private let patience: Duration

    /// - Parameter patience: how long a first load may take before the
    ///   library shows as it was last seen.
    init(client: WatchGuruClient, offline: OfflineClient, patience: Duration = FirstLoad.keptCopyAfter) {
        self.client = client
        self.offline = offline
        self.patience = patience
    }

    /// Counts loads, so only the newest one may change what is shown: a
    /// first load retrying for a few seconds (#298) must not land after a
    /// newer one for another filter and show the wrong titles under the chip.
    private var loadGeneration = 0

    /// The filter the titles on screen were loaded for (#369). Titles are
    /// only kept on screen while their own filter reloads: under a new chip
    /// they would be the wrong ones.
    private var shownFilter: WatchlistControllerAPI.Status_listWatchlist?

    /// The rows are the copy from last time, shown while a load is slow or
    /// for want of a connection, and no answer has replaced them yet (#439).
    private var isKeptCopy = false

    /// Nothing is known yet, or only what was known last time: the screen
    /// asks when it is back.
    var wantsAnswer: Bool {
        if case .loading = state { return true }
        return isKeptCopy
    }

    /// Changes made here and still being sent.
    private var changesUnderWay = 0

    func load() async {
        loadGeneration += 1
        let generation = loadGeneration
        let filter = filter
        let sameFilter = shownFilter == filter
        let before = state
        // Keep showing what is already on screen while the refresh runs.
        // Replacing a populated library with a spinner every time the user
        // returns to the tab is worse than briefly stale rows. A new filter
        // starts from the placeholder instead (#369).
        // The copy from last time stays also when its last title has just been
        // taken out: that is an empty library, not one still to be read.
        var emptied = false
        if case .empty = before { emptied = isKeptCopy }
        let keepsRows = sameFilter && (before.value != nil || emptied)
        if keepsRows {
            if let current = before.value { state = .refreshing(current) }
        } else {
            state = .loading
            isKeptCopy = false
        }
        // Only the whole library is kept, not one status of it.
        let meanwhile = keepsRows || filter != nil ? nil : Task { await showKeptCopy(for: generation) }
        defer { meanwhile?.cancel() }

        do {
            let offline = offline
            let read = !keepsRows
                ? try await FirstLoad.retrying { () async throws(APIFailure) in
                    try await offline.libraryRead(status: filter)
                }
                : try await offline.libraryRead(status: filter)
            guard generation == loadGeneration else { return }
            shownFilter = filter
            state = read.rows.isEmpty ? .empty : .content(read.rows)
            isKeptCopy = read.isKeptCopy
        } catch {
            guard generation == loadGeneration else { return }
            // A refresh of a library on screen that fails or is cut short
            // (#298) keeps the rows: what was loaded a minute ago is worth
            // more than an error page in its place. The rows as they are
            // now, that is: a removal or status change made while it ran
            // already replaced them and stays (#373).
            // So does the copy that came up while a first load was slow.
            if keepsRows || state.value != nil {
                state = Self.settled(state)
                return
            }
            if Task.isCancelled {
                // Left as loading under a new filter, so the tab tries again
                // on return rather than showing another filter's titles.
                state = sameFilter ? before : .loading
                return
            }
            state = .failed(error)
        }
    }

    /// The library as it was last seen, once a first load has taken too long.
    private func showKeptCopy(for generation: Int) async {
        try? await Task.sleep(for: patience)
        guard !Task.isCancelled, let kept = await offline.keptLibrary(), !kept.isEmpty else { return }
        // The answer, or another load, may have come meanwhile.
        guard !Task.isCancelled, generation == loadGeneration, case .loading = state else { return }
        shownFilter = nil
        state = .refreshing(kept)
        isKeptCopy = true
    }

    /// Makes a reload still reading pages keep its answer to itself (#400).
    /// It asked before the change about to be made, so landing after it
    /// would put a removed row back or undo a new status until the next
    /// load. The rows on screen are set by the change itself.
    /// ``changeMade()`` follows once the change has been sent.
    private func dropLoadInFlight() {
        loadGeneration += 1
        changesUnderWay += 1
    }

    /// Asks again where the load dropped for a change was the first answer:
    /// the rows are from last time then, perhaps from days ago, and would
    /// stay. After the last change, which the answer then has in it.
    private func changeMade() {
        changesUnderWay -= 1
        if changesUnderWay == 0, isKeptCopy { Task { await load() } }
    }

    /// What a refresh that kept the rows leaves once it ends without an
    /// answer: the rows still shown, no longer marked as refreshing. A user
    /// action during the refresh set them already, and they stay.
    nonisolated static func settled<Value>(_ state: ViewState<Value>) -> ViewState<Value> {
        if case .refreshing(let current) = state { return .content(current) }
        return state
    }

    /// Removes an item, optimistically.
    ///
    /// The row goes immediately and comes back if the call fails, so the user
    /// sees the outcome they asked for and a failure restores exactly what was
    /// there.
    func remove(_ item: WatchlistItemResponse) async {
        guard let before = state.value else { return }
        dropLoadInFlight()
        defer { changeMade() }
        let remaining = before.filter { $0.id != item.id }
        // Empty rather than an empty list, so the screen says the library
        // is empty instead of showing nothing under the chips.
        state = remaining.isEmpty ? .empty : .content(remaining)

        // Queued counts as done for the undo snackbar: the row is gone locally
        // and the removal will reach the server. Only a refusal puts it back.
        if case .failed = await offline.removeFromLibrary(
            itemId: item.id,
            mediaType: UsageAnalytics.MediaType(raw: item.title.titleType.rawValue),
            wasOnWatchlist: item.status == .watchlist
        ) {
            state = .content(before)
        }
    }

    /// Gives one title, or several at once (#159), a status.
    ///
    /// Optimistic, like removal: the rows change at once, and a title the
    /// filter no longer covers leaves the list. Sent one by one through the
    /// queue, so a selection made on a train still lands. A refusal from the
    /// server reloads, so the screen shows what was actually kept.
    ///
    /// - Returns: whether every change was sent or queued, for the haptic.
    @discardableResult
    func setStatus(_ status: UpdateWatchlistItem.Status, itemIds: Set<Int64>) async -> Bool {
        // The generated client has one status enum per model, all with the
        // same raw values.
        guard let before = state.value, !itemIds.isEmpty,
              let shown = WatchlistItemResponse.Status(rawValue: status.rawValue) else { return false }
        let changing = before.filter { itemIds.contains($0.id) && $0.status != shown }
        guard !changing.isEmpty else { return false }
        dropLoadInFlight()
        defer { changeMade() }

        let after: [WatchlistItemResponse] = before.compactMap { item in
            guard itemIds.contains(item.id) else { return item }
            if let filter, filter.rawValue != status.rawValue { return nil }
            var changed = item
            changed.status = shown
            return changed
        }
        state = after.isEmpty ? .empty : .content(after)

        var refused = false
        for item in changing {
            let written = await offline.updateLibraryItem(
                itemId: item.id, UpdateWatchlistItem(status: status),
                mediaType: UsageAnalytics.MediaType(raw: item.title.titleType.rawValue), source: .library)
            if case .failed(let failure) = written {
                if !refused { actionFailure = failure }
                refused = true
            }
        }
        if refused { await load() }
        return !refused
    }

    /// Takes several titles out of the library at once.
    func remove(itemIds: Set<Int64>) async {
        guard let before = state.value, !itemIds.isEmpty else { return }
        dropLoadInFlight()
        defer { changeMade() }
        let remaining = before.filter { !itemIds.contains($0.id) }
        state = remaining.isEmpty ? .empty : .content(remaining)

        var refused = false
        for item in before where itemIds.contains(item.id) {
            let written = await offline.removeFromLibrary(
                itemId: item.id,
                mediaType: UsageAnalytics.MediaType(raw: item.title.titleType.rawValue),
                wasOnWatchlist: item.status == .watchlist
            )
            if case .failed(let failure) = written {
                if !refused { actionFailure = failure }
                refused = true
            }
        }
        if refused { await load() }
    }
}

/// How the library is ordered (#228), chosen from the toolbar like the sort
/// menu in Music's and TV's libraries. Kept per device.
enum LibrarySort: String, CaseIterable, Identifiable {
    /// The server's order: newest first (manual priority first, if any).
    case recentlyAdded
    case title
    case rating
    case releaseDate

    var id: Self { self }

    static let storageKey = "library.sort"

    var label: LocalizedStringKey {
        switch self {
        case .recentlyAdded: "Recently added"
        case .title: "Title"
        case .rating: "Your rating"
        case .releaseDate: "Release date"
        }
    }

    /// The items in this order. Stable for equal keys, so ties keep the
    /// server's order.
    func sorted(_ items: [WatchlistItemResponse]) -> [WatchlistItemResponse] {
        let indexed = Array(items.enumerated())
        func stable(_ before: (EnumeratedSequence<[WatchlistItemResponse]>.Element, EnumeratedSequence<[WatchlistItemResponse]>.Element) -> Bool?) -> [WatchlistItemResponse] {
            indexed.sorted { a, b in before(a, b) ?? (a.offset < b.offset) }.map(\.element)
        }
        switch self {
        case .recentlyAdded:
            return items
        case .title:
            return stable { a, b in
                let order = a.element.title.primaryTitle.localizedStandardCompare(b.element.title.primaryTitle)
                return order == .orderedSame ? nil : order == .orderedAscending
            }
        case .rating:
            // Rated first, highest first; unrated keep their order after.
            return stable { a, b in
                switch (a.element.userRating, b.element.userRating) {
                case let (x?, y?): x == y ? nil : x > y
                case (.some, nil): true
                case (nil, .some): false
                case (nil, nil): nil
                }
            }
        case .releaseDate:
            return stable { a, b in
                switch (a.element.title.releaseDate, b.element.title.releaseDate) {
                case let (x?, y?): x == y ? nil : x > y
                case (.some, nil): true
                case (nil, .some): false
                case (nil, nil): nil
                }
            }
        }
    }
}

extension LibrarySort {

    /// What the screen shows of the loaded items: matching the search box,
    /// in this order (#228). Local: the library is already on the phone, so
    /// searching it costs no request and works offline.
    /// - Parameter animeOnly: the Anime chip (#263), on top of the status one.
    func arranged(_ items: [WatchlistItemResponse], query: String, animeOnly: Bool = false) -> [WatchlistItemResponse] {
        let needle = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let scoped = animeOnly ? items.filter { $0.title.anime == true } : items
        let matching = needle.isEmpty ? scoped : scoped.filter { item in
            item.title.primaryTitle.localizedStandardContains(needle)
                || (item.title.originalTitle?.localizedStandardContains(needle) ?? false)
        }
        return sorted(matching)
    }
}
