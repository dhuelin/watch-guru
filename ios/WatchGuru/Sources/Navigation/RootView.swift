import SwiftUI

/// The five tabs.
///
/// A `TabView` with a navigation container per tab, which is what gives each
/// tab its own back stack — the behaviour iOS users expect, and the reason
/// this is not one stack shared across tabs. Home brings its own (a split view
/// at regular width); the others are wrapped in a `NavigationStack` here.
struct RootView: View {

    @Environment(Session.self) private var session
    @Environment(AdsConsent.self) private var ads
    @Environment(\.scenePhase) private var scenePhase
    @State private var pending = 0
    @State private var showTasteSetup = false
    /// The tab on screen; a link to a title switches to Home, which shows it.
    @State private var tab = AppTab.home

    var body: some View {
        VStack(spacing: 0) {
            // Only when there is something to say. A permanent "synced" badge
            // is noise; "3 changes waiting" is information, and it is the
            // honest answer to "did my taps on the train count?".
            if pending > 0 {
                PendingChangesBanner(count: pending)
            }
            tabs
        }
        // On every return to the foreground, not on a timer: the moment worth
        // trying is when the user picks the phone up, which is also when the
        // signal is most likely to have come back.
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            _ = await session.offline.sync()
            pending = await session.offline.pendingCount()
            await session.refreshFriendsBadge()
        }
        // Once signed in rather than at launch: a consent form in front of
        // the sign-in screen would be the first thing a new user ever saw of
        // the app. Only the first call in a launch does anything.
        //
        // A new account then starts with the swipe taste setup (#120). Asked
        // of the server rather than remembered on the phone, so it is shown
        // once per account, not once per install, and never to accounts that
        // existed before it. After the consent form, never alongside it: two
        // things presenting at once means one of them fails to appear.
        .task {
            await ads.gather()
            if let taste = try? await session.client.tasteProfile(), taste.onboardedAt == nil {
                showTasteSetup = true
            }
        }
        .onChange(of: DeepLinks.shared.pendingTitleId, initial: true) { _, id in
            if id != nil { tab = .home }
        }
        // ⌘1 to ⌘5 switch tabs on an iPad keyboard, listed when ⌘ is held,
        // as in Apple's own tabbed apps (#234).
        .background { TabShortcuts(tab: $tab) }
        .fullScreenCover(isPresented: $showTasteSetup) {
            TasteSetupView(firstStep: .welcome) { showTasteSetup = false }
        }
    }

    // The `Tab` builder and a sidebar on iOS 18, where an iPad shows the five
    // sections down the side instead of along the bottom; `.tabItem` below
    // that, since the deployment target is 17. Everything else the app relies
    // on -- @Observable, ContentUnavailableView -- genuinely is iOS 17, so the
    // floor stays.
    @ViewBuilder
    private var tabs: some View {
        if #available(iOS 18, *) {
            TabView(selection: $tab) {
                // HomeView brings its own container: a split view at regular
                // width.
                Tab("Home", systemImage: "house", value: AppTab.home) {
                    HomeView().adBanner()
                }
                Tab("Search", systemImage: "magnifyingglass", value: AppTab.search) {
                    NavigationStack { SearchView() }.adBanner()
                }
                Tab("Library", systemImage: "books.vertical", value: AppTab.library) {
                    NavigationStack { LibraryView() }.adBanner()
                }
                Tab("Friends", systemImage: "person.2", value: AppTab.friends) {
                    NavigationStack { FriendsView() }.adBanner()
                }
                .badge(session.friendsBadge)
                Tab("Profile", systemImage: "person", value: AppTab.profile) {
                    NavigationStack { ProfileView() }.adBanner()
                }
            }
            // A tab bar on iPhone and in compact width, a sidebar on iPad at
            // regular width, switchable by the user.
            .tabViewStyle(.sidebarAdaptable)
        } else {
            TabView(selection: $tab) {
                HomeView()
                    .adBanner()
                    .tag(AppTab.home)
                    .tabItem { Label("Home", systemImage: "house") }
                NavigationStack { SearchView() }
                    .adBanner()
                    .tag(AppTab.search)
                    .tabItem { Label("Search", systemImage: "magnifyingglass") }
                NavigationStack { LibraryView() }
                    .adBanner()
                    .tag(AppTab.library)
                    .tabItem { Label("Library", systemImage: "books.vertical") }
                NavigationStack { FriendsView() }
                    .adBanner()
                    .tag(AppTab.friends)
                    .tabItem { Label("Friends", systemImage: "person.2") }
                    .badge(session.friendsBadge)
                NavigationStack { ProfileView() }
                    .adBanner()
                    .tag(AppTab.profile)
                    .tabItem { Label("Profile", systemImage: "person") }
            }
        }
    }
}

/// Invisible buttons that carry the tab shortcuts. A keyboard shortcut needs
/// a control on screen; these take no space and VoiceOver skips them.
private struct TabShortcuts: View {
    @Binding var tab: AppTab

    var body: some View {
        ZStack {
            Button("Home") { tab = .home }.keyboardShortcut("1")
            Button("Search") { tab = .search }.keyboardShortcut("2")
            Button("Library") { tab = .library }.keyboardShortcut("3")
            Button("Friends") { tab = .friends }.keyboardShortcut("4")
            Button("Profile") { tab = .profile }.keyboardShortcut("5")
        }
        .opacity(0)
        .frame(width: 0, height: 0)
        .accessibilityHidden(true)
    }
}

/// The five tabs, for selection.
enum AppTab: Hashable {
    case home, search, library, friends, profile
}

/// "Some of what you did is not on the server yet."
///
/// Deliberately not an error. Nothing has gone wrong: the changes are stored
/// and will be sent. It exists so a user who marked three episodes underground
/// can see that the app knows about them.
private struct PendingChangesBanner: View {

    let count: Int

    var body: some View {
        (count == 1 ? Text("1 change waiting to sync") : Text("\(count) changes waiting to sync"))
            .font(.footnote)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .background(Color.accentColor.opacity(0.12))
    }
}

#Preview {
    RootView()
        .environment(AdsConsent())
        .environment(Session(tokens: InMemoryTokenStore(tokens: Tokens(
            accessToken: "preview",
            refreshToken: "preview",
            accessTokenExpiresAt: .distantFuture
        ))))
}
