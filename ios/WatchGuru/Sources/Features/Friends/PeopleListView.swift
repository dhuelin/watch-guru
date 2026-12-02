import SwiftUI
import WatchGuruAPI

/// Which list a ``PeopleListView`` shows.
enum PeopleListKind: Hashable {
    case followers, following, requests, blocked
}

/// Followers, following, follow requests or blocked accounts.
///
/// Followers and following arrive a page at a time, the next as the list nears
/// its end. Requests and blocks come whole: answering them is the point, and a
/// list that shrinks as it is answered is not one to page through.
struct PeopleListView: View {

    let kind: PeopleListKind
    var handle: String?

    @Environment(Session.self) private var session
    @State private var state: ViewState<[SocialUserResponse]> = .loading
    @State private var pending: Set<String> = []
    @State private var nextPage = 0
    @State private var exhausted = false
    @State private var loadingMore = false
    @State private var failure: String?

    /// The server's page size for followers and following.
    private static let pageSize = 50

    var body: some View {
        Group {
            switch state {
            case .content(let people), .refreshing(let people):
                List(people, id: \.handle) { user in
                    row(user)
                        .onAppear {
                            if user.handle == people.suffix(5).first?.handle {
                                Task { await loadMore() }
                            }
                        }
                }
            case .empty:
                FullScreenMessage(title: emptyTitle, symbol: emptySymbol)
            case .failed(let failure):
                FailureView(failure: failure) { Task { await load() } }
            case .loading:
                ProgressView()
            }
        }
        .navigationTitle(title)
        .task { await load() }
        .refreshable { await load() }
        .alert(
            Text(verbatim: failure ?? ""),
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
    }

    @ViewBuilder
    private func row(_ user: SocialUserResponse) -> some View {
        let busy = pending.contains(user.handle)
        switch kind {
        case .followers, .following:
            NavigationLink {
                UserProfileView(handle: user.handle)
            } label: {
                PersonRow(user: user)
            }
        case .requests:
            VStack(alignment: .leading, spacing: 8) {
                NavigationLink {
                    UserProfileView(handle: user.handle)
                } label: {
                    PersonRow(user: user)
                }
                HStack {
                    Button("Decline") { Task { await answer(user.handle) { try await $0.declineFollowRequest(handle: $1) } } }
                        .buttonStyle(.bordered)
                    Button("Accept") { Task { await answer(user.handle) { try await $0.acceptFollowRequest(handle: $1) } } }
                        .buttonStyle(.borderedProminent)
                }
                .disabled(busy)
            }
        case .blocked:
            // A blocked account's profile is closed to the person who blocked
            // it too; the row is for unblocking.
            HStack {
                PersonRow(user: user)
                Spacer()
                Button("Unblock") { Task { await answer(user.handle) { try await $0.unblock(handle: $1) } } }
                    .buttonStyle(.bordered)
                    .disabled(busy)
            }
        }
    }

    private var title: Text {
        switch kind {
        case .followers: Text("Followers")
        case .following: Text("Following")
        case .requests: Text("Follow requests")
        case .blocked: Text("Blocked accounts")
        }
    }

    private var emptyTitle: String {
        switch kind {
        case .followers: String(localized: "No followers yet.")
        case .following: String(localized: "Not following anyone yet.")
        case .requests: String(localized: "No requests waiting.")
        case .blocked: String(localized: "You haven't blocked anyone.")
        }
    }

    private var emptySymbol: String {
        switch kind {
        case .followers, .following: "person.2"
        case .requests: "person.badge.plus"
        case .blocked: "hand.raised"
        }
    }

    private func fetch(page: Int) async throws(APIFailure) -> [SocialUserResponse] {
        switch kind {
        case .followers: try await session.client.followers(handle: handle ?? "", page: page)
        case .following: try await session.client.following(handle: handle ?? "", page: page)
        case .requests: try await session.client.followRequests()
        case .blocked: try await session.client.blockedPeople()
        }
    }

    private var paged: Bool { kind == .followers || kind == .following }

    private func load() async {
        do {
            let people = try await fetch(page: 0)
            nextPage = 1
            exhausted = !paged || people.count < Self.pageSize
            state = people.isEmpty ? .empty : .content(people)
        } catch {
            if state.value == nil { state = .failed(error) }
        }
    }

    private func loadMore() async {
        guard let current = state.value, !exhausted, !loadingMore else { return }
        loadingMore = true
        defer { loadingMore = false }
        // A failure is left to the next scroll; the rows shown are still right.
        guard let more = try? await fetch(page: nextPage) else { return }
        nextPage += 1
        exhausted = more.count < Self.pageSize
        let seen = Set(current.map(\.handle))
        state = .content(current + more.filter { !seen.contains($0.handle) })
    }

    /// Does it, then takes the row out: it has been dealt with.
    private func answer(
        _ handle: String,
        _ operation: (WatchGuruClient, String) async throws -> Void
    ) async {
        guard !pending.contains(handle) else { return }
        pending.insert(handle)
        defer { pending.remove(handle) }
        do {
            try await operation(session.client, handle)
            let rest = (state.value ?? []).filter { $0.handle != handle }
            state = rest.isEmpty ? .empty : .content(rest)
        } catch {
            failure = (error as? APIFailure)?.socialMessage
                ?? String(localized: "That didn't work. Please try again.")
        }
    }
}
