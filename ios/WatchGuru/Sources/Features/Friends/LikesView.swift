import SwiftUI
import WatchGuruAPI

/// Who liked what the caller watched, newest first (#186).
///
/// Opening it clears the likes part of the Friends badge, up to the newest
/// like shown, so one that arrives meanwhile keeps it. A row's avatar opens
/// the person, the rest opens the title.
struct LikesView: View {

    /// Called once the list has been marked seen, so the badge can go.
    var seen: () -> Void = {}

    @Environment(Session.self) private var session
    @State private var state: ViewState<[LikeActivityResponse]> = .loading
    /// 20 is the server's page size for this list.
    @State private var pages = PageCount(size: 20)
    @State private var openTitle: Int64?
    @State private var openUser: String?

    var body: some View {
        Group {
            switch state {
            case .loading:
                SkeletonList(people: true, style: .insetGrouped)
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .empty:
                ContentUnavailableView {
                    Label("No likes yet", systemImage: "heart")
                } description: {
                    Text("When people who follow you like something you watched, it shows up here.")
                }
            case .content(let items), .refreshing(let items):
                List {
                    ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                        LikeRow(
                            item: item,
                            openTitle: { openTitle = item.titleId },
                            openPerson: { openUser = item.person.handle }
                        )
                        .asksForMore(pages.canAsk && index >= items.count - 5) { await loadMore() }
                    }
                    ListEndRow(end: pages.end) { await loadMore(retry: true) }
                }
                .pullToRefresh { await load() }
            }
        }
        .navigationTitle("Likes")
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(item: $openTitle) { TitleDetailView(titleId: $0) }
        .navigationDestination(item: $openUser) { UserProfileView(handle: $0) }
        // Once: coming back from a title must not reset the paging.
        .task { if case .loading = state { await load() } }
        .screenView(.friendsLikes)
    }

    private func load() async {
        let mine = pages.beginReload()
        do {
            let page = try await session.client.likes(page: 0)
            guard pages.endReload(mine, rows: page.count) else { return }
            state = page.isEmpty ? .empty : .content(page)
            if let newest = page.first {
                try? await session.client.likesSeen(through: newest.likedAt)
                await session.refreshFriendsBadge()
                seen()
            }
        } catch {
            guard pages.endReload(mine, rows: nil) else { return }
            if state.value == nil { state = .failed(error) }
        }
    }

    private func loadMore(retry: Bool = false) async {
        guard state.value != nil, let mine = pages.beginPage(retry: retry) else { return }
        let page = try? await session.client.likes(page: pages.next)
        guard pages.endPage(mine, rows: page?.count), let page, let current = state.value else { return }
        // Pages are by offset: a like arriving in between pushes the last
        // row onto the next page too.
        var seenKeys = Set(current.map { "\($0.viewingId)/\($0.person.handle)" })
        state = .content(current + page.filter { seenKeys.insert("\($0.viewingId)/\($0.person.handle)").inserted })
    }
}

/// One like: who, on what, when.
private struct LikeRow: View {
    let item: LikeActivityResponse
    let openTitle: () -> Void
    let openPerson: () -> Void

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Button(action: openPerson) {
                Avatar(name: item.person.name, handle: item.person.handle)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Circle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("Open \(item.person.name)'s profile"))
            Button(action: openTitle) {
                HStack(alignment: .top, spacing: 12) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("\(item.person.name) liked \(item.title)").lineLimit(2)
                        if let shown = episode(), let heard = episode(EpisodePlace.spoken) {
                            Text(verbatim: shown)
                                .font(.subheadline).foregroundStyle(Color.textSecondary).lineLimit(1)
                                .accessibilityLabel(heard)
                        }
                        Text(verbatim: item.likedAt.formatted(.relative(presentation: .named)))
                            .font(.footnote).foregroundStyle(Color.textSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    PosterView(url: item.posterUrl.flatMap(URL.init(string:)), title: item.title)
                        .frame(width: 40)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                        .accessibilityHidden(true)
                }
                .contentShape(Rectangle())
                .accessibilityElement(children: .combine)
            }
            .buttonStyle(.plain)
        }
    }

    /// "S1 E4 · Name", the newest episode of what was liked; nil for a film.
    /// Heard in full with EpisodePlace.spoken (#381).
    private func episode(_ place: (String) -> String = EpisodePlace.short) -> String? {
        guard let code = item.episodeCode.map(place) else { return nil }
        return [code, item.episodeName].compactMap { $0 }.joined(separator: " · ")
    }
}

/// Who liked one of the caller's own viewings (#186). Only its owner gets here.
struct LikersView: View {
    let viewingId: Int64

    @Environment(Session.self) private var session
    @State private var state: ViewState<[SocialUserResponse]> = .loading

    var body: some View {
        Group {
            switch state {
            case .loading:
                SkeletonList(people: true, style: .insetGrouped)
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .empty:
                ContentUnavailableView("No likes yet", systemImage: "heart")
            case .content(let people), .refreshing(let people):
                List(people, id: \.handle) { user in
                    NavigationLink {
                        UserProfileView(handle: user.handle)
                    } label: {
                        PersonRow(user: user)
                    }
                }
            }
        }
        .navigationTitle("Liked by")
        .navigationBarTitleDisplayMode(.inline)
        .task { if case .loading = state { await load() } }
        .screenView(.friendsLikers)
    }

    private func load() async {
        do {
            let people = try await session.client.likers(viewingId: viewingId)
            state = people.isEmpty ? .empty : .content(people)
        } catch {
            if state.value == nil { state = .failed(error) }
        }
    }
}
