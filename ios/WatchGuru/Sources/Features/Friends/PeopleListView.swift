import SwiftUI
import WatchGuruAPI

/// Which list a ``PeopleListView`` shows.
enum PeopleListKind: Hashable {
    case followers, following, requests, blocked
}

/// Followers, following, follow requests or blocked accounts.
///
/// Every list arrives a page at a time, the next as the list nears its end.
struct PeopleListView: View {

    let kind: PeopleListKind
    var handle: String?

    @Environment(Session.self) private var session
    @State private var state: ViewState<[SocialUserResponse]> = .loading
    @State private var pending: Set<String> = []
    /// 50 is the server's page size for every people list.
    @State private var pages = PageCount(size: 50)
    @State private var failure: String?
    /// A profile opened from a request row, which holds buttons of its own and
    /// so cannot be a link.
    @State private var opened: String?
    /// Requests accepted on this screen: their rows stay, offering to
    /// follow back, until the user leaves.
    @State private var accepted: Set<String> = []

    var body: some View {
        Group {
            switch state {
            case .content(let people), .refreshing(let people):
                List {
                    ForEach(Array(people.enumerated()), id: \.element.handle) { index, user in
                        row(user)
                            .asksForMore(pages.canAsk && index >= people.count - 5) { await loadMore() }
                    }
                    ListEndRow(end: pages.end) { await loadMore(retry: true) }
                }
            case .empty:
                FullScreenMessage(title: emptyTitle, symbol: emptySymbol)
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .loading:
                SkeletonList(people: true, style: .insetGrouped)
            }
        }
        .navigationTitle(title)
        .navigationDestination(item: $opened) { UserProfileView(handle: $0) }
        .task { await load() }
        // Somebody blocked from a profile opened here leaves the list.
        .onChange(of: session.socialRevision) { Task { await load() } }
        .pullToRefresh { await load() }
        .alert(
            Text(verbatim: failure ?? ""),
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        .screenView(.friendsPeople)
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
        case .requests where accepted.contains(user.handle):
            HStack(spacing: 8) {
                Button { opened = user.handle } label: {
                    PersonRow(user: user).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                Spacer(minLength: 0)
                switch user.followState {
                case ._none:
                    Button("Follow back") { Task { await followBack(user) } }
                        .prominentAction()
                        .disabled(busy)
                case .requested:
                    Text("Requested").font(.subheadline).foregroundStyle(Color.textSecondary)
                case .following:
                    Text("Following (state)").font(.subheadline).foregroundStyle(Color.textSecondary)
                case .unknownDefaultOpenApi:
                    EmptyView()
                }
            }
        case .requests:
            // Three separate targets in one row: the person, Decline and
            // Accept. A NavigationLink would swallow taps on the other two.
            HStack(spacing: 8) {
                Button { opened = user.handle } label: {
                    PersonRow(user: user).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                Spacer(minLength: 0)
                Button {
                    Task { await answer(user.handle) { try await $0.declineFollowRequest(handle: $1) } }
                } label: {
                    Image(systemName: "xmark")
                }
                .buttonStyle(.bordered)
                .accessibilityLabel(Text("Decline"))
                Button("Accept") { Task { await accept(user.handle) } }
                    .prominentAction()
            }
            .disabled(busy)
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
        case .requests: try await session.client.followRequests(page: page)
        case .blocked: try await session.client.blockedPeople(page: page)
        }
    }

    private func load() async {
        let mine = pages.beginReload()
        do {
            let people = try await fetch(page: 0)
            guard pages.endReload(mine, rows: people.count) else { return }
            state = people.isEmpty ? .empty : .content(people)
        } catch {
            guard pages.endReload(mine, rows: nil) else { return }
            if state.value == nil { state = .failed(error) }
        }
    }

    private func loadMore(retry: Bool = false) async {
        guard state.value != nil, let mine = pages.beginPage(retry: retry) else { return }
        let more = try? await fetch(page: pages.next)
        guard pages.endPage(mine, rows: more?.count), let more else { return }
        // The rows as they are now: one answered meanwhile stays away.
        let current = state.value ?? []
        let seen = Set(current.map(\.handle))
        let rows = current + more.filter { !seen.contains($0.handle) }
        state = rows.isEmpty ? .empty : .content(rows)
    }

    /// Accepts, and keeps the row to offer following back, the way Instagram
    /// does: the moment someone is let in is when following them is wanted.
    private func accept(_ handle: String) async {
        guard !pending.contains(handle) else { return }
        pending.insert(handle)
        defer { pending.remove(handle) }
        do {
            try await session.client.acceptFollowRequest(handle: handle)
            accepted.insert(handle)
            await session.refreshFriendsBadge()
        } catch {
            failure = error.socialMessage
        }
    }

    private func followBack(_ user: SocialUserResponse) async {
        guard !pending.contains(user.handle) else { return }
        pending.insert(user.handle)
        defer { pending.remove(user.handle) }
        do {
            let now = try await session.client.follow(handle: user.handle)
            guard let people = state.value else { return }
            state = .content(people.map { person in
                guard person.handle == user.handle else { return person }
                var changed = person
                changed.followState = now
                return changed
            })
        } catch {
            failure = error.socialMessage
        }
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
            if kind == .requests { await session.refreshFriendsBadge() }
        } catch {
            failure = (error as? APIFailure)?.socialMessage
                ?? String(localized: "That didn't work. Please try again.")
        }
    }
}
