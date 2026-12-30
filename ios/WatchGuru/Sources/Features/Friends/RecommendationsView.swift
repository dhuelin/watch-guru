import SwiftUI
import WatchGuruAPI

/// What people have recommended to the caller, newest first.
///
/// Opening it counts as having seen them all, which clears the badge on the
/// Friends tab. A row opens the title; the avatar opens the person; a swipe
/// or the context menu dismisses or reports.
struct RecommendationsView: View {

    /// Called once the list has been marked seen, so the badge can go.
    var seen: () -> Void = {}

    @Environment(Session.self) private var session
    @State private var state: ViewState<[RecommendationResponse]> = .loading
    /// 50 is the server's page size for this list.
    @State private var pages = PageCount(size: 50)
    @State private var openTitle: Int64?
    @State private var openUser: String?
    @State private var reporting: RecommendationResponse?
    @State private var notice: String?
    /// What to say once the report sheet has gone: an alert raised while it
    /// is still up would never appear.
    @State private var afterReport: String?
    /// Recommendations whose title is being added, and those added here:
    /// the list from the server is not read again just for this.
    @State private var adding: Set<Int64> = []
    @State private var added: Set<Int64> = []

    var body: some View {
        Group {
            switch state {
            case .loading:
                SkeletonList(people: true, style: .insetGrouped)
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .empty:
                ContentUnavailableView {
                    Label("Nothing yet", systemImage: "hand.thumbsup")
                } description: {
                    Text("When people you follow recommend something to you, it shows up here.")
                }
            case .content(let items), .refreshing(let items):
                List {
                    ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                        RecommendationRow(
                            item: item,
                            openTitle: {
                                UsageAnalytics.log(.recommendationOpened(.friend))
                                openTitle = item.titleId
                            },
                            openPerson: { openUser = item.handle },
                            dismiss: { Task { await dismiss(item) } },
                            report: { reporting = item },
                            library: libraryState(of: item),
                            add: { Task { await addToWatchlist(item) } }
                        )
                        .swipeActions {
                            Button("Dismiss", role: .destructive) { Task { await dismiss(item) } }
                                .tint(Color.negativeFill)
                            Button("Report") { reporting = item }
                                .tint(Color.cautionFill)
                        }
                        .contextMenu {
                            if case .canAdd = libraryState(of: item) {
                                Button("Add to Watchlist", systemImage: "bookmark") {
                                    Task { await addToWatchlist(item) }
                                }
                            }
                            Button("Dismiss", systemImage: "xmark") { Task { await dismiss(item) } }
                            Button("Report", systemImage: "exclamationmark.bubble", role: .destructive) {
                                reporting = item
                            }
                        }
                        .asksForMore(pages.canAsk && index >= items.count - 5) { await loadMore() }
                    }
                    ListEndRow(end: pages.end) { await loadMore(retry: true) }
                }
                .pullToRefresh { await load() }
            }
        }
        .navigationTitle("Recommended to you")
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(item: $openTitle) { TitleDetailView(titleId: $0) }
        .navigationDestination(item: $openUser) { UserProfileView(handle: $0) }
        // Once: coming back from a title must not reset the paging.
        .task { if case .loading = state { await load() } }
        .sheet(item: $reporting, onDismiss: {
            notice = afterReport
            afterReport = nil
        }) { item in
            NavigationStack {
                ReportView(name: item.name) { reason, note in
                    await report(item, reason: reason, note: note)
                }
            }
        }
        .alert(
            Text(verbatim: notice ?? ""),
            isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        .screenView(.friendsRecommendations)
    }

    private func load() async {
        let mine = pages.beginReload()
        do {
            let page = try await session.client.recommendations(page: 0)
            guard pages.endReload(mine, rows: page.count) else { return }
            state = page.isEmpty ? .empty : .content(page)
            if let newest = page.first {
                try? await session.client.recommendationsSeen(throughId: newest.id)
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
        let page = try? await session.client.recommendations(page: pages.next)
        guard pages.endPage(mine, rows: page?.count), let page else { return }
        // The rows as they are now: one dismissed meanwhile stays away.
        let current = state.value ?? []
        let rows = current + page.filter { new in !current.contains { $0.id == new.id } }
        state = rows.isEmpty ? .empty : .content(rows)
    }

    private func libraryState(of item: RecommendationResponse) -> RecommendationRow.Library {
        if item.inLibrary == true || added.contains(item.id) { return .inLibrary }
        if adding.contains(item.id) { return .adding }
        // An older server sends neither field: offer nothing rather than guess.
        guard item.inLibrary == false, item.providerId != nil else { return .unknown }
        return .canAdd
    }

    /// Onto the watchlist, through the offline queue like every other add.
    /// The recommendation stays: adding it is not dismissing it.
    private func addToWatchlist(_ item: RecommendationResponse) async {
        guard let providerId = item.providerId, !adding.contains(item.id) else { return }
        adding.insert(item.id)
        defer { adding.remove(item.id) }
        let written = await session.offline.addToLibrary(AddToWatchlist(
            providerId: providerId,
            titleType: AddToWatchlist.TitleType(rawValue: item.titleType.rawValue) ?? .movie
        ), source: .recommendation)
        if case .failed(let failure) = written {
            notice = failure.socialMessage
            return
        }
        // Every recommendation of the same title is now in the library.
        let same = (state.value ?? []).filter { $0.titleId == item.titleId }.map(\.id)
        added.formUnion(same + [item.id])
        session.watchRevision += 1
    }

    /// Removed at once; put back if the server says no.
    private func dismiss(_ item: RecommendationResponse) async {
        remove(item)
        do {
            try await session.client.dismissRecommendation(id: item.id)
        } catch {
            notice = error.socialMessage
            await load()
        }
    }

    private func report(_ item: RecommendationResponse, reason: ReportReason, note: String) async -> Bool {
        do {
            try await session.client.reportRecommendation(id: item.id, reason: reason, note: note)
            remove(item)
            afterReport = String(localized: "Thanks. We'll review this within 24 hours.")
            return true
        } catch {
            afterReport = error.socialMessage
            return false
        }
    }

    private func remove(_ item: RecommendationResponse) {
        guard let items = state.value else { return }
        let rest = items.filter { $0.id != item.id }
        state = rest.isEmpty ? .empty : .content(rest)
    }
}

/// Who recommended what, with their note, and a visible menu to dismiss or
/// report it (also a swipe and a context menu).
private struct RecommendationRow: View {
    let item: RecommendationResponse
    let openTitle: () -> Void
    let openPerson: () -> Void
    let dismiss: () -> Void
    let report: () -> Void
    var library: Library = .unknown
    var add: () -> Void = {}

    enum Library { case unknown, canAdd, adding, inLibrary }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Button(action: openPerson) {
                Avatar(name: item.name, handle: item.handle)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Circle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("Open \(item.name)'s profile"))
            VStack(alignment: .leading, spacing: 0) {
                Button(action: openTitle) {
                    HStack(alignment: .top, spacing: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("\(item.name) recommends \(titleText)").lineLimit(2)
                            if let note = item.note {
                                Text(verbatim: "“\(note)”").font(.callout).lineLimit(4)
                            }
                            Text(verbatim: item.createdAt.formatted(.relative(presentation: .named)))
                                .font(.footnote).foregroundStyle(Color.textSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        PosterView(url: item.posterUrl.flatMap(URL.init(string:)), title: item.title)
                            .frame(width: 40)
                            .clipShape(RoundedRectangle(cornerRadius: 6))
                    }
                    .contentShape(Rectangle())
                    .accessibilityElement(children: .combine)
                }
                .buttonStyle(.plain)
                libraryControl
            }
            Menu {
                Button("Dismiss", systemImage: "xmark", action: dismiss)
                Button("Report", systemImage: "exclamationmark.bubble", role: .destructive, action: report)
            } label: {
                Image(systemName: "ellipsis")
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("More options"))
        }
    }

    /// Under the title, outside its button, so adding never opens the title.
    @ViewBuilder
    private var libraryControl: some View {
        switch library {
        case .unknown:
            EmptyView()
        case .canAdd:
            Button(action: add) {
                Label("Add to Watchlist", systemImage: "bookmark")
                    .font(.footnote.weight(.semibold))
                    .frame(minHeight: 44)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("Add \(item.title) to your Watchlist"))
        case .adding:
            ProgressView().frame(minHeight: 44)
        case .inLibrary:
            Label("In your library", systemImage: "checkmark")
                .font(.footnote)
                .foregroundStyle(Color.textSecondary)
        }
    }

    private var titleText: String {
        item.year.map { "\(item.title) (\($0))" } ?? item.title
    }
}
