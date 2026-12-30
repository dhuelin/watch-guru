import SwiftUI
import WatchGuruAPI

/// The Friends tab (#90).
///
/// Before a profile exists it is an invitation and nothing else: no search
/// field, no lists, because none of them work without one, and a search that
/// answers "make a profile first" is a worse first impression than saying so.
struct FriendsView: View {

    @Environment(Session.self) private var session
    @Environment(\.openURL) private var openURL
    @State private var state: ViewState<SocialStatusResponse> = .loading
    @State private var query = ""
    /// Whether the search field is active: the screen then shows only the
    /// search (#299).
    @State private var searchPresented = false
    @State private var results: ViewState<[SocialUserResponse]> = .empty
    @State private var editing = false
    /// The profile's web address, while the share sheet is up.
    @State private var sharing: ShareItem?
    /// The invitation, while its share sheet is up.
    @State private var inviting: ShareItem?
    @State private var confirmingLeave = false
    @State private var failure: String?
    /// A list opened from a control that cannot itself be a link: two counts
    /// in one row, or a menu item.
    @State private var openList: PeopleListDestination?
    /// What the people the caller follows have watched, and where the next page starts.
    @State private var feed: ViewState<[FeedItemResponse]> = .loading
    @State private var feedNext: String?
    @State private var feedEnd = ListEnd.complete
    /// The first page is on its way again: the next one is asked for after it.
    @State private var feedReloading = false
    /// Bumped by every fresh load, so a page that arrives after one is dropped
    /// rather than appended to a list it no longer follows.
    @State private var feedGeneration = 0
    @State private var openTitle: Int64?
    @State private var openUser: String?
    @State private var openRecommendations = false
    /// The newest recommendation not yet looked at, shown as a card in the feed.
    @State private var newestRecommendation: RecommendationResponse?
    /// "Add to Watchlist" taps on feed cards, by title.
    @State private var wanted: [Int64: FeedCard.WantState] = [:]
    /// Likes as tapped, by feed entry, ahead of the feed itself.
    @State private var likes: [Int64: FeedCard.Likes] = [:]
    /// Entries with a like on its way; a tap meanwhile is sent after it.
    @State private var likesSending: Set<Int64> = []

    var body: some View {
        Group {
            switch state {
            case .content(let status), .refreshing(let status):
                if !status.enabled {
                    FullScreenMessage(
                        title: String(localized: "Friends isn't available right now."),
                        symbol: "person.2"
                    )
                } else if let own = status.profile {
                    profile(own, status: status)
                } else {
                    intro(status)
                }
            case .failed(let failure):
                FailureView(failure: failure) { Task { await load() } }
            case .loading:
                ProfileSkeleton()
            case .empty:
                EmptyView()
            }
        }
        .navigationTitle("Friends")
        .shareSheet($sharing, counting: .profile)
        .shareSheet($inviting, counting: .invite)
        .toolbar { toolbar }
        // Every time the tab comes back into view: the screens it opens are
        // where counts and requests change.
        .task { await load() }
        // Somebody just blocked leaves the feed and the results.
        .onChange(of: session.socialRevision) { Task { await load() } }
        // A profile somebody's web page linked to (#428).
        .onChange(of: DeepLinks.shared.pendingProfile, initial: true) { openLinkedProfile() }
        .onChange(of: state.value?.profile?.handle) { openLinkedProfile() }
        .navigationDestination(item: $openList) { destination in
            PeopleListView(kind: destination.kind, handle: destination.handle)
        }
        .navigationDestination(item: $openTitle) { TitleDetailView(titleId: $0) }
        // By handle: a link (#428) can swap one open profile for another, and a
        // reused screen would act on the new person under the old one's data.
        .navigationDestination(item: $openUser) { UserProfileView(handle: $0).id($0) }
        .navigationDestination(isPresented: $openRecommendations) {
            RecommendationsView { Task { await load() } }
        }
        .sheet(isPresented: $editing, onDismiss: { Task { await load() } }) {
            NavigationStack { EditSocialProfileView() }
        }
        .confirmationDialog("Delete your Friends profile?", isPresented: $confirmingLeave, titleVisibility: .visible) {
            Button("Delete", role: .destructive) { Task { await leave() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your profile is deleted, along with your followers and everyone you follow. Your library and history stay. People you blocked stay blocked.")
        }
        .alert(
            Text(verbatim: failure ?? ""),
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        .screenView(.friends)
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        if let status = state.value, status.enabled, status.profile != nil {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button("Edit profile") { editing = true }
                    if let own = status.profile, own.webProfile == true, !own.hidden, let url = WebProfile.url(handle: own.handle) {
                        Button("Share profile", systemImage: "square.and.arrow.up") {
                            sharing = ShareItem(url: url)
                        }
                    }
                    Button("Invite friends", systemImage: "person.badge.plus") {
                        inviting = Invite.item(from: status.profile)
                    }
                    Button("Blocked accounts") { openList = PeopleListDestination(kind: .blocked) }
                    if let url = URL(string: status.guidelinesUrl) {
                        Button("Community guidelines") { openURL(url) }
                    }
                    Button("Delete Friends profile", role: .destructive) { confirmingLeave = true }
                } label: {
                    Label("More options", systemImage: "ellipsis.circle")
                }
            }
        }
    }

    private func intro(_ status: SocialStatusResponse) -> some View {
        // A moderator has barred this account from Friends: saying so beats
        // an invite whose button can only fail.
        let banned = status.banned == true
        return ContentUnavailableView {
            if banned {
                Label("Friends is not available", systemImage: "person.2.slash")
            } else {
                Label("Find your friends", systemImage: "person.2")
            }
        } description: {
            if banned {
                Text("A moderator has removed this account from Friends for breaking the community guidelines. Everything else in Watch Guru works as before. If you think this is a mistake, write to support@moonwiselabs.com.")
            } else {
                Text("Make a profile to find friends and follow each other. What you watch stays private unless you choose to share it with your followers.")
            }
        } actions: {
            if !banned {
                Button("Create your profile") { editing = true }
                    .prominentAction()
                Button("Invite friends") { inviting = Invite.item(from: nil) }
            }
            if let url = URL(string: status.guidelinesUrl) {
                Button("Community guidelines") { openURL(url) }
            }
            // Watch Guru's own quizzes need no profile.
            NavigationLink {
                QuizListView()
            } label: {
                Label("Take a quiz", systemImage: "questionmark.bubble")
            }
            .buttonStyle(.bordered)
            .padding(.top, 8)
        }
    }

    private func profile(_ own: OwnSocialProfileResponse, status: SocialStatusResponse) -> some View {
        List {
            Group {
                // While searching, only the search and what it found (#299): the
                // profile, requests and feed above the results hid them.
                if isSearching {
                    searchSection
                } else {
                    Section {
                        HStack(spacing: 16) {
                            Avatar(name: own.name, handle: own.handle, size: 64)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(own.name).font(.title3.weight(.semibold))
                                Text("@\(own.handle)").foregroundStyle(Color.textSecondary)
                                Text(own.visibility.label).font(.caption).foregroundStyle(Color.textSecondary)
                            }
                        }
                        .accessibilityElement(children: .combine)
                        // Buttons rather than links: two links in one row would both
                        // answer a tap anywhere on it.
                        HStack {
                            Button {
                                openList = PeopleListDestination(kind: .followers, handle: own.handle)
                            } label: {
                                CountLabel(value: own.followers, label: "Followers")
                            }
                            Button {
                                openList = PeopleListDestination(kind: .following, handle: own.handle)
                            } label: {
                                CountLabel(value: own.following, label: "Following")
                            }
                        }
                        .buttonStyle(.borderless)
                        .foregroundStyle(.primary)
                    }
                    if own.hidden {
                        Section {
                            Text("A moderator has hidden your profile. Other people can't see it.")
                        }
                    }
                    if !own.guidelinesAccepted {
                        Section {
                            Text("The community guidelines have changed. Review and accept them to keep using Friends.")
                            Button("Review and accept") { editing = true }
                        }
                    }
                    // Shown whenever there could be requests, so where to find them is
                    // learnt before the first one arrives.
                    if own.pendingRequests > 0 || own.visibility == .approved {
                        Section {
                            NavigationLink {
                                PeopleListView(kind: .requests)
                            } label: {
                                LabeledContent("Follow requests") {
                                    if own.pendingRequests > 0 {
                                        Text(own.pendingRequests, format: .number)
                                    }
                                }
                            }
                        }
                    }
                    // Always there once one may use Friends: recommendations come from
                    // the people one follows, and this is where they will be.
                    if own.guidelinesAccepted {
                        Section {
                            NavigationLink {
                                RecommendationsView { Task { await load() } }
                            } label: {
                                LabeledContent("Recommended to you") {
                                    if own.unseenRecommendations > 0 {
                                        Text("\(own.unseenRecommendations) new")
                                    }
                                }
                            }
                            // Who liked what you watched (#186).
                            NavigationLink {
                                LikesView { Task { await load() } }
                            } label: {
                                LabeledContent("Likes") {
                                    if let unseen = own.unseenLikes, unseen > 0 {
                                        Text("\(unseen) new likes")
                                    }
                                }
                            }
                        }
                    }
                    Section {
                        NavigationLink {
                            QuizListView()
                        } label: {
                            Label {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Quizzes")
                                    Text("Test what you know about films and series")
                                        .font(.footnote).foregroundStyle(Color.textSecondary)
                                }
                            } icon: {
                                Image(systemName: "questionmark.bubble")
                            }
                        }
                    }
                    // Not searching: what the people one follows have been watching.
                    if !own.hidden, own.guidelinesAccepted {
                        feedSection(own)
                    }
                }
            }
            // Every row on the card colour, so the profile rows and the feed's
            // cards are one tone in dark mode too. Rows that set their own
            // background (the people rail) keep it.
            .listRowBackground(Color.cardBackground)
        }
        .searchable(text: $query, isPresented: $searchPresented, prompt: "Search by name or @handle")
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .task(id: query) { await search() }
        // While searching, a pull asks the search again, not the hidden profile.
        .pullToRefresh {
            if isSearching { await search() } else { await load() }
        }
        // Cards on the tinted screen, like the other main tabs, so the
        // feed's cards read as cards.
        .cardList()
    }

    /// The feed as cards: the people in it as a row of avatars, the newest
    /// unseen recommendation, then one card per entry.
    @ViewBuilder
    private func feedSection(_ own: OwnSocialProfileResponse) -> some View {
        switch feed {
        case .content(let items), .refreshing(let items):
            Section {
                RecentPeopleRail(items: items) { openUser = $0 }
            } header: {
                Text("From people you follow")
            }
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())

            if let recommendation = newestRecommendation {
                CardRow {
                    RecommendationCard(
                        item: recommendation,
                        openTitle: { openTitle = recommendation.titleId },
                        seeAll: { openRecommendations = true }
                    )
                }
            }

            ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                CardRow {
                    FeedCard(
                        item: item,
                        want: wanted[item.titleId],
                        likes: likes[item.id] ?? FeedCard.Likes(count: item.likes, liked: item.liked),
                        openTitle: { openTitle = item.titleId },
                        openPerson: { openUser = item.handle },
                        wantToWatch: { Task { await wantToWatch(item.titleId) } },
                        toggleLike: { toggleLike(item) }
                    )
                    .buttonStyle(.borderless)
                    .asksForMore(feedEnd == .more && !feedReloading && index >= items.count - 5) { await loadMoreFeed() }
                }
            }
            ListEndRow(end: feedEnd) { await loadMoreFeed(retry: true) }
        case .failed(let failure):
            Section("From people you follow") {
                Text(failure.socialMessage).foregroundStyle(Color.textSecondary)
                Button("Retry") {
                    feed = .loading
                    Task { await loadFeed() }
                }
            }
        case .loading:
            Section("From people you follow") {
                SkeletonRows(rows: 4)
            }
        case .empty:
            Section("From people you follow") {
                Text("Nothing yet. When people you follow share what they watch, it shows up here.")
                    .foregroundStyle(Color.textSecondary)
                // Says how to join in, to someone who has not.
                if !own.shareWatching {
                    Button("Share what you watch") { editing = true }
                }
                Button("Invite friends") { inviting = Invite.item(from: own) }
            }
        }
    }

    /// Flips the heart at once and sends it. Taps while one is on its way
    /// are not lost: the sender keeps going until the server agrees with
    /// what is shown.
    private func toggleLike(_ item: FeedItemResponse) {
        let shown = likes[item.id] ?? FeedCard.Likes(count: item.likes, liked: item.liked)
        likes[item.id] = FeedCard.Likes(count: max(0, shown.count + (shown.liked ? -1 : 1)), liked: !shown.liked)
        guard !likesSending.contains(item.id) else { return }
        likesSending.insert(item.id)
        Task { await sendLike(item.id) }
    }

    private func sendLike(_ id: Int64) async {
        defer { likesSending.remove(id) }
        while let wanted = likes[id]?.liked {
            do {
                let saved = try await session.client.setLiked(viewingId: id, wanted)
                // Tapped again meanwhile: send that too.
                guard likes[id]?.liked == wanted else { continue }
                likes[id] = FeedCard.Likes(count: saved.likes, liked: saved.liked)
                return
            } catch {
                guard likes[id]?.liked == wanted else { continue }
                if let shown = likes[id] {
                    likes[id] = FeedCard.Likes(count: max(0, shown.count + (wanted ? -1 : 1)), liked: !wanted)
                }
                failure = error.socialMessage
                return
            }
        }
    }

    /// Adds a title from the feed to the watchlist.
    ///
    /// The feed knows the title but not the user's library, so the title is
    /// read first: one already in the library is left as it is, whatever its
    /// status, rather than moved back to the watchlist.
    private func wantToWatch(_ titleId: Int64) async {
        guard wanted[titleId] == nil else { return }
        wanted[titleId] = .adding
        do {
            let title = try await session.client.title(titleId)
            if title.library != nil {
                wanted[titleId] = .alreadyInLibrary
                return
            }
            // Through the offline layer like every other add, so it is
            // counted, refreshes the widget, and survives a dropped network.
            // Queued counts as added: it is stored and it will be sent.
            let written = await session.offline.addToLibrary(AddToWatchlist(
                providerId: title.providerId,
                status: .watchlist,
                titleType: AddToWatchlist.TitleType(rawValue: title.titleType.rawValue) ?? .movie
            ), source: .friend)
            if case .failed(let refusal) = written {
                wanted[titleId] = nil
                failure = refusal.socialMessage
                return
            }
            wanted[titleId] = .added
        } catch {
            wanted[titleId] = nil
            failure = error.socialMessage
        }
    }

    private var isSearching: Bool { searchPresented || !query.isEmpty }

    @ViewBuilder
    private var searchSection: some View {
        Section {
            switch results {
            case .empty:
                Text("Find friends by their name or @handle.").foregroundStyle(Color.textSecondary)
            case .loading:
                SkeletonRows(rows: 3, people: true)
            case .failed(let failure):
                Text(failure.socialMessage).foregroundStyle(Color.textSecondary)
            case .content(let people), .refreshing(let people):
                if people.isEmpty {
                    Text("Nobody found by that name.").foregroundStyle(Color.textSecondary)
                } else {
                    ForEach(people, id: \.handle) { user in
                        NavigationLink {
                            UserProfileView(handle: user.handle)
                        } label: {
                            PersonRow(user: user)
                        }
                    }
                }
            }
        }
    }

    /// Shows the profile a link asked for. It waits while the caller has no
    /// profile of their own: nobody's can be seen without one, so the
    /// invitation to make one comes first and the link's profile after it.
    private func openLinkedProfile() {
        guard state.value?.profile != nil, let handle = DeepLinks.shared.pendingProfile else { return }
        DeepLinks.shared.pendingProfile = nil
        openUser = handle
    }

    private func load() async {
        if let current = state.value { state = .refreshing(current) }
        // A title added here may have been removed elsewhere since.
        wanted = wanted.filter { $0.value == .adding }
        do {
            let status = try await session.client.socialStatus()
            state = .content(status)
            session.friendsBadge = Session.friendsBadge(status)
            if let own = status.profile, !own.hidden, own.guidelinesAccepted {
                await loadFeed()
                await loadNewestRecommendation(unseen: own.unseenRecommendations)
            }
        } catch {
            // A background refresh that fails keeps what is on screen.
            if let current = state.value { state = .content(current) } else { state = .failed(error) }
        }
    }

    /// Only asked for when there is something unseen: the count is already
    /// on the status, so a user with nothing new costs no request.
    private func loadNewestRecommendation(unseen: Int) async {
        guard unseen > 0 else {
            newestRecommendation = nil
            return
        }
        newestRecommendation = (try? await session.client.recommendations(page: 0))?.first { !$0.seen }
    }

    private func loadFeed() async {
        feedGeneration += 1
        let generation = feedGeneration
        feedReloading = true
        let likesBefore = likes
        let sendingBefore = likesSending
        do {
            let page = try await session.client.socialFeed(cursor: nil)
            guard generation == feedGeneration else { return }
            feedReloading = false
            feedNext = page.next
            feedEnd = page.next == nil ? .complete : .more
            // The fresh page knows the likes that were settled before it was
            // asked for; any tap since, or still on its way, stays ahead of it.
            likes = likes.filter { id, shown in
                sendingBefore.contains(id) || likesSending.contains(id) || likesBefore[id] != shown
            }
            feed = page.items.isEmpty ? .empty : .content(page.items)
        } catch {
            guard generation == feedGeneration else { return }
            feedReloading = false
            // A refresh that fails keeps the entries already shown. The page
            // it dropped is asked for by the button.
            if feedEnd == .loading { feedEnd = .failed }
            if feed.value == nil { feed = .failed(error) }
        }
    }

    private func loadMoreFeed(retry: Bool = false) async {
        guard feed.value != nil, !feedReloading, let cursor = feedNext else { return }
        guard feedEnd == .more || (retry && feedEnd == .failed) else { return }
        let generation = feedGeneration
        feedEnd = .loading
        do {
            let page = try await session.client.socialFeed(cursor: cursor)
            // A refresh started meanwhile owns the list now.
            guard generation == feedGeneration, let shown = feed.value else { return }
            feedNext = page.next
            feedEnd = page.next == nil ? .complete : .more
            feed = .content(shown + page.items)
        } catch {
            if generation == feedGeneration { feedEnd = .failed }
        }
    }

    /// Debounced by the task restarting on each keystroke: only a query that
    /// sits still for 300 ms is sent.
    private func search() async {
        let trimmed = query.trimmingCharacters(in: .whitespaces)
        let cleaned = trimmed.hasPrefix("@") ? String(trimmed.dropFirst()) : trimmed
        guard cleaned.count >= 2 else {
            results = .empty
            return
        }
        try? await Task.sleep(for: .milliseconds(300))
        guard !Task.isCancelled else { return }
        results = .loading
        do {
            let people = try await session.client.searchPeople(cleaned)
            guard !Task.isCancelled else { return }
            results = .content(people)
        } catch {
            guard !Task.isCancelled else { return }
            results = .failed(error)
        }
    }

    private func leave() async {
        do {
            try await session.client.leaveSocial()
            query = ""
            await load()
        } catch {
            failure = error.socialMessage
        }
    }
}

/// A number over its label, read as one phrase.
struct CountLabel: View {
    let value: Int
    let label: LocalizedStringKey

    var body: some View {
        VStack(spacing: 2) {
            Text(value, format: .number).font(.title3.weight(.semibold))
            Text(label).font(.caption).foregroundStyle(Color.textSecondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}

/// Which people list to open, and whose.
struct PeopleListDestination: Hashable {
    let kind: PeopleListKind
    var handle: String?
}
