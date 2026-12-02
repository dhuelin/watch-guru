import SwiftUI

/// The five tabs.
///
/// A `TabView` with a navigation container per tab, which is what gives each
/// tab its own back stack — the behaviour iOS users expect, and the reason
/// this is not one stack shared across tabs. Home brings its own (a split view
/// at regular width); the others are wrapped in a `NavigationStack` here.
struct RootView: View {

    @Environment(Session.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @State private var pending = 0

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
            TabView {
                // HomeView brings its own container: a split view at regular
                // width.
                Tab("Home", systemImage: "house") {
                    HomeView()
                }
                Tab("Search", systemImage: "magnifyingglass") {
                    NavigationStack { SearchView() }
                }
                Tab("Library", systemImage: "books.vertical") {
                    NavigationStack { LibraryView() }
                }
                Tab("Friends", systemImage: "person.2") {
                    NavigationStack { FriendsView() }
                }
                Tab("Profile", systemImage: "person") {
                    NavigationStack { ProfileView() }
                }
            }
            // A tab bar on iPhone and in compact width, a sidebar on iPad at
            // regular width, switchable by the user.
            .tabViewStyle(.sidebarAdaptable)
        } else {
            TabView {
                HomeView()
                    .tabItem { Label("Home", systemImage: "house") }
                NavigationStack { SearchView() }
                    .tabItem { Label("Search", systemImage: "magnifyingglass") }
                NavigationStack { LibraryView() }
                    .tabItem { Label("Library", systemImage: "books.vertical") }
                NavigationStack { FriendsView() }
                    .tabItem { Label("Friends", systemImage: "person.2") }
                NavigationStack { ProfileView() }
                    .tabItem { Label("Profile", systemImage: "person") }
            }
        }
    }
}

/// "Some of what you did is not on the server yet."
///
/// Deliberately not an error. Nothing has gone wrong: the changes are stored
/// and will be sent. It exists so a user who marked three episodes underground
/// can see that the app knows about them.
private struct PendingChangesBanner: View {

    let count: Int

    var body: some View {
        Text(count == 1 ? "1 change waiting to sync" : "\(count) changes waiting to sync")
            .font(.footnote)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .background(Color.accentColor.opacity(0.12))
    }
}

#Preview {
    RootView()
        .environment(Session(tokens: InMemoryTokenStore(tokens: Tokens(
            accessToken: "preview",
            refreshToken: "preview",
            accessTokenExpiresAt: .distantFuture
        ))))
}
