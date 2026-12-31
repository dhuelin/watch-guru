import SwiftUI
import WatchGuruAPI

/// A list somebody shared by link (#295), read-only: their order, their
/// notes, and whose it is. Opened from `watchguru://lists/shared/{token}`,
/// pushed onto Library's stack.
struct SharedListView: View {
    let token: String

    @Environment(Session.self) private var session
    @Environment(\.openURL) private var openURL
    @State private var state: ViewState<SharedListResponse> = .loading
    @State private var noMailApp = false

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
        .toolbar {
            if let list = state.value, !list.own {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button("Report", systemImage: "exclamationmark.bubble", role: .destructive, action: report)
                    } label: {
                        Label("More options", systemImage: "ellipsis.circle")
                    }
                }
            }
        }
        .alert("No mail app", isPresented: $noMailApp) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("The address has been copied. Write to support@moonwiselabs.com from any mail app.")
        }
        .task { await load() }
    }

    /// A mail to support that names the list. By mail rather than through
    /// Friends' reports, because a list opens for people without a Friends
    /// profile, and its owner may have none either.
    private func report() {
        let link = DeepLinks.sharedListURL(token: token)?.absoluteString ?? token
        guard let url = Diagnostics.mail(
            subject: String(localized: "Problem with Watch Guru"),
            body: "\n\n\(Diagnostics.English.reportedList) " + link + "\n" + Diagnostics.mailFooter
        ) else { return }
        openURL(url) { accepted in
            if !accepted {
                UIPasteboard.general.string = Diagnostics.supportAddress + "\n\(Diagnostics.English.reportedList) " + link
                noMailApp = true
            }
        }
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
