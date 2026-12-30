import SwiftUI
import WatchGuruAPI

/// A list somebody shared by link (#295), read-only: their order, their
/// notes, and whose it is. Opened from `watchguru://lists/shared/{token}`,
/// pushed onto Library's stack.
struct SharedListView: View {
    let token: String

    @Environment(Session.self) private var session
    @State private var state: ViewState<SharedListResponse> = .loading

    var body: some View {
        Group {
            switch state {
            case .loading:
                SkeletonList(style: .plain)
            case .failed(.notFound):
                // Taken back or deleted: trying again cannot help.
                ContentUnavailableView(
                    "This list is no longer shared",
                    systemImage: "list.bullet.rectangle.portrait",
                    description: Text("Ask whoever sent it for a new link.")
                )
            case .failed(let failure):
                FailureView(failure: failure) { Task { await load() } }
            case .empty:
                EmptyView()
            case .content(let list), .refreshing(let list):
                content(list)
            }
        }
        .navigationTitle(state.value.map { Text(verbatim: $0.name) } ?? Text("Shared list"))
        .navigationBarTitleDisplayMode(.large)
        .navigationDestination(for: ListTitleRoute.self) { route in
            TitleDetailView(titleId: route.titleId)
        }
        .task { await load() }
    }

    @ViewBuilder
    private func content(_ list: SharedListResponse) -> some View {
        List {
            Section {
                if let owner = ownerLine(list) {
                    Text(verbatim: owner)
                        .font(.subheadline.weight(.semibold))
                        .listRowSeparator(.hidden)
                }
                if let description = list.description, !description.isEmpty {
                    Text(verbatim: description)
                        .font(.subheadline)
                        .foregroundStyle(Color.textSecondary)
                        .listRowSeparator(.hidden)
                }
            }
            if list.items.isEmpty {
                ContentUnavailableView("No titles yet", systemImage: "list.bullet.rectangle.portrait")
                    .listRowSeparator(.hidden)
            } else {
                ForEach(list.items, id: \.titleId) { item in
                    NavigationLink(value: ListTitleRoute(titleId: item.titleId)) {
                        ListItemRow(item: item)
                    }
                }
                Text("\(list.items.count) titles")
                    .font(.footnote)
                    .foregroundStyle(Color.textSecondary)
                    .frame(maxWidth: .infinity)
                    .listRowSeparator(.hidden, edges: .bottom)
            }
        }
        .listStyle(.plain)
        .screenBackground()
        .pullToRefresh { await load() }
    }

    /// "By Dana (@dana)", or nothing when the owner has no Friends profile.
    private func ownerLine(_ list: SharedListResponse) -> String? {
        if list.own { return String(localized: "Your list") }
        guard let name = list.ownerName else { return nil }
        if let handle = list.ownerHandle {
            return String(localized: "By \(name) (@\(handle))")
        }
        return String(localized: "By \(name)")
    }

    private func load() async {
        let shown = state.value
        if let shown { state = .refreshing(shown) }
        let result: Result<SharedListResponse, APIFailure>
        do throws(APIFailure) {
            result = .success(try await session.client.sharedList(token: token))
        } catch {
            result = .failure(error)
        }
        switch result {
        case .success(let list):
            state = .content(list)
        case .failure(let error):
            if let shown { state = .content(shown) } else { state = .failed(error) }
        }
    }
}
