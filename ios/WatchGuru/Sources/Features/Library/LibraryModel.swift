import Foundation
import Observation
import WatchGuruAPI

@Observable
@MainActor
final class LibraryModel {

    private(set) var state: ViewState<[WatchlistItemResponse]> = .loading
    var filter: WatchlistControllerAPI.Status_listWatchlist? {
        didSet {
            guard filter != oldValue else { return }
            Task { await load() }
        }
    }

    private let client: WatchGuruClient
    private let offline: OfflineClient

    init(client: WatchGuruClient, offline: OfflineClient) {
        self.client = client
        self.offline = offline
    }

    func load() async {
        // Keep showing what is already on screen while the refresh runs.
        // Replacing a populated library with a spinner every time the user
        // returns to the tab is worse than briefly stale rows.
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }

        do {
            let items = try await offline.library(status: filter)
            state = items.isEmpty ? .empty : .content(items)
        } catch {
            // A failed refresh of a library that is on screen keeps the
            // library: what was loaded a minute ago is worth more than an
            // error page in its place.
            if case .refreshing(let current) = state {
                state = .content(current)
            } else {
                state = .failed(error)
            }
        }
    }

    /// Removes an item, optimistically.
    ///
    /// The row goes immediately and comes back if the call fails, so the user
    /// sees the outcome they asked for and a failure restores exactly what was
    /// there.
    func remove(_ item: WatchlistItemResponse) async {
        guard let before = state.value else { return }
        let remaining = before.filter { $0.id != item.id }
        // Empty rather than an empty list, so the screen says the library
        // is empty instead of showing nothing under the chips.
        state = remaining.isEmpty ? .empty : .content(remaining)

        // Queued counts as done for the undo snackbar: the row is gone locally
        // and the removal will reach the server. Only a refusal puts it back.
        if case .failed = await offline.removeFromLibrary(itemId: item.id) {
            state = .content(before)
        }
    }

    /// Gives several titles one of the quick statuses at once (#159).
    ///
    /// Optimistic, like removal: the rows change at once, and a title the
    /// filter no longer covers leaves the list. Sent one by one through the
    /// queue, so a selection made on a train still lands. A refusal from the
    /// server reloads, so the screen shows what was actually kept.
    ///
    /// - Returns: whether every change was sent or queued, for the haptic.
    @discardableResult
    func setStatus(_ status: QuickStatus, itemIds: Set<Int64>) async -> Bool {
        guard let before = state.value, !itemIds.isEmpty else { return false }
        let changing = before.filter { itemIds.contains($0.id) && $0.status != status.itemStatus }
        guard !changing.isEmpty else { return false }

        let after: [WatchlistItemResponse] = before.compactMap { item in
            guard itemIds.contains(item.id) else { return item }
            if let filter, filter.rawValue != status.rawValue { return nil }
            var changed = item
            changed.status = status.itemStatus
            return changed
        }
        state = after.isEmpty ? .empty : .content(after)

        var refused = false
        for item in changing {
            let written = await offline.updateLibraryItem(
                itemId: item.id, UpdateWatchlistItem(status: status.updateStatus))
            if case .failed = written { refused = true }
        }
        if refused { await load() }
        return !refused
    }

    /// Takes several titles out of the library at once.
    func remove(itemIds: Set<Int64>) async {
        guard let before = state.value, !itemIds.isEmpty else { return }
        let remaining = before.filter { !itemIds.contains($0.id) }
        state = remaining.isEmpty ? .empty : .content(remaining)

        var refused = false
        for id in itemIds {
            if case .failed = await offline.removeFromLibrary(itemId: id) { refused = true }
        }
        if refused { await load() }
    }
}
