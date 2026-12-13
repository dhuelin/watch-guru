import Foundation
import Observation
import SwiftUI
import WatchGuruAPI

/// Where a list opens: by id, with its name for the bar while it loads.
struct ListRoute: Hashable {
    let id: Int64
    let name: String
}

/// A title opened from a list. A type of its own, so a list's screen can
/// open titles wherever it is pushed without a second destination for the
/// library's `Int64`.
struct ListTitleRoute: Hashable {
    let titleId: Int64
}

/// The user's custom lists (#256), most recently changed first.
@Observable
@MainActor
final class ListsModel {

    private(set) var state: ViewState<[ListSummaryResponse]> = .loading
    /// A deletion the server refused, for an alert.
    var failure: APIFailure?

    private let client: WatchGuruClient

    init(client: WatchGuruClient) {
        self.client = client
    }

    func load() async {
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }
        do {
            let lists = try await client.lists()
            state = lists.isEmpty ? .empty : .content(lists)
        } catch {
            if case .refreshing(let current) = state {
                state = .content(current)
            } else {
                state = .failed(error)
            }
        }
    }

    /// Optimistic: the row goes at once and comes back if the call fails.
    func delete(_ list: ListSummaryResponse) async {
        guard let before = state.value else { return }
        let remaining = before.filter { $0.id != list.id }
        state = remaining.isEmpty ? .empty : .content(remaining)
        do {
            try await client.deleteList(list.id)
        } catch {
            state = .content(before)
            failure = error
        }
    }
}

/// One list and its titles, in the owner's order.
@Observable
@MainActor
final class ListDetailModel {

    private(set) var state: ViewState<ListDetailResponse> = .loading
    /// A change the server refused, for an alert.
    var failure: APIFailure?
    /// Set once the list is deleted, so the screen can go back.
    private(set) var deleted = false

    let id: Int64
    private let client: WatchGuruClient

    init(id: Int64, client: WatchGuruClient) {
        self.id = id
        self.client = client
    }

    var list: ListDetailResponse? { state.value }

    func load() async {
        let shown = state.value
        if let shown {
            state = .refreshing(shown)
        } else {
            state = .loading
        }
        let result: Result<ListDetailResponse, APIFailure>
        do throws(APIFailure) {
            result = .success(try await client.list(id))
        } catch {
            result = .failure(error)
        }
        switch result {
        case .success(let list):
            state = .content(list)
        case .failure(let error):
            // A failed refresh keeps what was on screen.
            if let shown {
                state = .content(shown)
            } else {
                state = .failed(error)
            }
        }
    }

    /// Removes titles at once; puts them back if the server refuses.
    func remove(titleIds: [Int64]) async {
        guard var list = state.value else { return }
        let before = list
        list.items.removeAll { titleIds.contains($0.titleId) }
        state = .content(list)
        for titleId in titleIds {
            do {
                try await client.removeFromList(id, titleId: titleId)
            } catch {
                state = .content(before)
                failure = error
                await load()
                return
            }
        }
    }

    /// Moves titles at once and sends the whole new order. When another
    /// device changed the list meanwhile, the server refuses it; the screen
    /// then shows the list as it is now.
    func move(from source: IndexSet, to destination: Int) {
        guard var list = state.value else { return }
        list.items.move(fromOffsets: source, toOffset: destination)
        state = .content(list)
        pendingOrder = list.items.map(\.titleId)
        guard !sendingOrder else { return }
        Task { await sendOrder() }
    }

    /// The newest order not yet sent. Moves made while one is on its way
    /// wait and go as one, so an older answer never undoes a newer move.
    private var pendingOrder: [Int64]?
    private var sendingOrder = false

    private func sendOrder() async {
        sendingOrder = true
        defer { sendingOrder = false }
        while let order = pendingOrder {
            pendingOrder = nil
            do {
                let saved = try await client.reorderList(id, titleIds: order)
                if pendingOrder == nil { state = .content(saved) }
            } catch {
                pendingOrder = nil
                // 409: another device changed the list meanwhile. Showing it
                // as it is now says enough; anything else is worth an alert.
                if case .unexpected(status: 409?, _) = error {} else { failure = error }
                await load()
            }
        }
    }

    func setNote(_ note: String, titleId: Int64) async {
        do {
            let saved = try await client.setListNote(id, titleId: titleId, note: note)
            guard var list = state.value,
                  let index = list.items.firstIndex(where: { $0.titleId == titleId }) else { return }
            list.items[index] = saved
            state = .content(list)
        } catch {
            failure = error
        }
    }

    /// Shares the list by link or takes the link back (#295). - Returns: the
    /// list as it is now, or nil when the server refused.
    @discardableResult
    func setShared(_ shared: Bool) async -> ListDetailResponse? {
        do {
            let list = try await client.setListShared(id, shared: shared)
            state = .content(list)
            return list
        } catch {
            failure = error
            return nil
        }
    }

    /// The list as the editor saved it.
    func replace(_ list: ListDetailResponse) {
        state = .content(list)
    }

    func delete() async {
        do {
            try await client.deleteList(id)
            deleted = true
        } catch {
            failure = error
        }
    }
}
