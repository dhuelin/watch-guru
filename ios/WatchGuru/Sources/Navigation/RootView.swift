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
    @Environment(\.undoManager) private var undoManager
    @State private var showTasteSetup = false
    /// The tab on screen; a link to a title switches to Home, which shows it.
    @State private var tab = AppTab.home

    var body: some View {
        tabs
        .environment(\.openSearch, {
            session.freshSearches += 1
            tab = .search
        })
        .environment(\.openLibrary, { tab = .library })
        // Changes waiting to sync show at the bottom of each tab
        // (`syncStatus()`), not above the whole tab view (#231).
        // On every return to the foreground, not on a timer: the moment worth
        // trying is when the user picks the phone up, which is also when the
        // signal is most likely to have come back.
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            ImageLoader.shared.tryAgain()
            await session.offline.sync()
            session.pendingChanges = await session.offline.pendingCount()
            await session.refreshFriendsBadge()
        }
        // And when the connection comes back with the app still open (#412).
        .task {
            for await _ in Reachability.returns() {
                ImageLoader.shared.tryAgain()
                await session.offline.sync()
            }
        }
        // Once signed in rather than at launch: a consent form in front of
        // the sign-in screen would be the first thing a new user ever saw of
        // the app. Only the first call in a launch does anything.
        //
        // A new account starts with the swipe taste setup (#120). Asked of
        // the server rather than remembered on the phone, so it is shown once
        // per account, not once per install, and never to accounts that
        // existed before it.
        //
        // The ad consent form and Apple's tracking prompt come after it, not
        // before (#232): three prompts in a row before the user has seen
        // anything of the app is what the HIG warns against, and a prompt
        // answered after seeing some value is answered more kindly. Never
        // alongside it either: two things presenting at once means one of
        // them fails to appear.
        .task {
            // No UI: the consent status and analytics, so the taste setup's
            // own events count where consent is not needed.
            await ads.prepare()
            if let taste = try? await session.client.tasteProfile(), taste.onboardedAt == nil {
                showTasteSetup = true
            } else {
                await ads.gather()
            }
        }
        // Ads only once the backend says so (#214); the cached answer at
        // launch, then each new one.
        .onChange(of: session.update.adsEnabled, initial: true) { _, on in
            Task { await ads.setEnabled(on) }
        }
        // Shake, three-finger swipe and ⌘Z undo a mark (#224).
        .onAppear { session.undo.undoManager = undoManager }
        // Signed out or expired: the tabs go, and so do their undos, so the
        // next person on a shared phone cannot shake away this one's marks.
        .onDisappear { session.undo.reset() }
        .onChange(of: undoManager) { _, manager in session.undo.undoManager = manager }
        // Said once when changes start waiting, rather than by the line in
        // each of five tabs.
        .onChange(of: session.pendingChanges) { before, now in
            guard now > 0, before == 0 else { return }
            AccessibilityNotification.Announcement(
                String(localized: "\(now) changes waiting to sync")
            ).post()
        }
        // The same for changes that were given up, each time there are more,
        // and when the notice is already there as the app opens (then the
        // two values are the same). At high priority: this tends to arrive
        // while VoiceOver is still reading the screen that has just
        // appeared, and would be dropped.
        .onChange(of: session.lostChanges, initial: true) { before, now in
            guard now > 0, now >= before else { return }
            var notice = AttributedString(String(localized: "\(now) changes could not be applied"))
            notice.accessibilitySpeechAnnouncementPriority = .high
            AccessibilityNotification.Announcement(notice).post()
        }
        .onChange(of: DeepLinks.shared.pendingTitleId, initial: true) { _, id in
            if id != nil { tab = .home }
        }
        // The Coming up widget's header (#281): Home, on its Coming up half.
        .onChange(of: DeepLinks.shared.pendingComingUp, initial: true) { _, pending in
            if pending { tab = .home }
        }
        // A list somebody shared (#295) opens in Library, where lists live:
        // pushed rather than a sheet, so it never collides with one already up.
        .onChange(of: DeepLinks.shared.pendingSharedList, initial: true) { _, link in
            if link != nil { tab = .library }
        }
        // A title somebody shared (#466) opens in Search, where a title known
        // only by TMDB's number is opened anyway.
        .onChange(of: DeepLinks.shared.pendingSharedTitle, initial: true) { _, title in
            if title != nil { tab = .search }
        }
        // A Friends profile, from its page on the web (#428).
        .onChange(of: DeepLinks.shared.pendingProfile, initial: true) { _, handle in
            if handle != nil { tab = .friends }
        }
        // ⌘1 to ⌘5 switch tabs on an iPad keyboard, listed when ⌘ is held,
        // as in Apple's own tabbed apps (#234).
        .background { TabShortcuts(tab: $tab) }
        .fullScreenCover(isPresented: $showTasteSetup, onDismiss: {
            Task { await ads.gather() }
        }) {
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
                    HomeView { tab = .library }.undoBanner().syncStatus().adBanner()
                }
                // The system's search tab (#227): its own title and symbol,
                // set apart at the trailing end of the bar on iOS 26 and at
                // the top of the iPad sidebar, as in Music and TV.
                Tab(value: AppTab.search, role: .search) {
                    NavigationStack { SearchView() }.undoBanner().syncStatus().adBanner()
                }
                Tab("Library", systemImage: "books.vertical", value: AppTab.library) {
                    NavigationStack { LibraryView() }.undoBanner().syncStatus().adBanner()
                }
                Tab("Friends", systemImage: "person.2", value: AppTab.friends) {
                    NavigationStack { FriendsView() }.undoBanner().syncStatus().adBanner()
                }
                .badge(session.friendsBadge)
                Tab("Profile", systemImage: "person", value: AppTab.profile) {
                    NavigationStack { ProfileView() }.undoBanner().syncStatus().adBanner()
                }
            }
            // A tab bar on iPhone and in compact width, a sidebar on iPad at
            // regular width, switchable by the user.
            .tabViewStyle(.sidebarAdaptable)
            .tabBarMinimizesOnScroll()
        } else {
            TabView(selection: $tab) {
                HomeView { tab = .library }
                    .undoBanner().syncStatus().adBanner()
                    .tag(AppTab.home)
                    .tabItem { Label("Home", systemImage: "house") }
                NavigationStack { SearchView() }
                    .undoBanner().syncStatus().adBanner()
                    .tag(AppTab.search)
                    .tabItem { Label("Search", systemImage: "magnifyingglass") }
                NavigationStack { LibraryView() }
                    .undoBanner().syncStatus().adBanner()
                    .tag(AppTab.library)
                    .tabItem { Label("Library", systemImage: "books.vertical") }
                NavigationStack { FriendsView() }
                    .undoBanner().syncStatus().adBanner()
                    .tag(AppTab.friends)
                    .tabItem { Label("Friends", systemImage: "person.2") }
                    .badge(session.friendsBadge)
                NavigationStack { ProfileView() }
                    .undoBanner().syncStatus().adBanner()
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
/// can see that the app knows about them. Only when there is something to
/// say: a permanent "synced" badge is noise.
///
/// A quiet line at the bottom of the tab, as Mail and Photos show sync status
/// in their bottom bar, rather than a strip above the whole tab view that
/// pushed every screen down and ran across the iPad sidebar (#231).
private struct SyncStatusModifier: ViewModifier {

    @Environment(Session.self) private var session

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 6) {
                if session.lostChanges > 0 {
                    LostChangesLabel(count: session.lostChanges) { session.lostChangesSeen() }
                        .transition(.opacity)
                }
                if session.pendingChanges > 0 {
                    PendingChangesLabel(count: session.pendingChanges)
                        .transition(.opacity)
                }
            }
            .padding(.bottom, session.lostChanges > 0 || session.pendingChanges > 0 ? 6 : 0)
        }
        .animation(.easeInOut(duration: 0.2), value: session.pendingChanges > 0)
        .animation(.easeInOut(duration: 0.2), value: session.lostChanges > 0)
    }
}

/// "Some of what you did will not happen."
///
/// The other line's opposite, and rare: the server refused a change that
/// waited, or kept failing on it for a day. It stays until it is answered:
/// a banner that left by itself after a few seconds would mostly be shown to
/// nobody, since the queue is usually sent as the app opens.
///
/// The words and a button of its own, as on Android: what the tap does is
/// written on it, it shows that it is pressed, and its hit region is the 44
/// points Apple asks for however small the text.
private struct LostChangesLabel: View {

    @Environment(\.dynamicTypeSize) private var textSize

    let count: Int
    let dismiss: () -> Void

    var body: some View {
        // Side by side. At the accessibility text sizes one above the other:
        // there the words need the whole width, over several lines.
        let stacked = textSize.isAccessibilitySize
        let layout = stacked ? AnyLayout(VStackLayout(spacing: 0)) : AnyLayout(HStackLayout(spacing: 4))
        layout {
            Label {
                Text("\(count) changes could not be applied")
            } icon: {
                Image(systemName: "exclamationmark.icloud")
            }
            .foregroundStyle(Color.negative)
            Button(action: dismiss) {
                Text("OK")
                    .fontWeight(.semibold)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
        }
        .font(.footnote)
        .padding(.leading, 14)
        .padding(.trailing, stacked ? 14 : 6)
        .padding(.top, stacked ? 10 : 0)
        .padding(.bottom, stacked ? 4 : 0)
        // Not a capsule: over several lines its round ends would cut into
        // the corners of the text. On one line this looks the same.
        .floatingGlass(in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        // Never from edge to edge, however long the words in a language.
        .padding(.horizontal, 12)
    }
}

private struct PendingChangesLabel: View {

    let count: Int

    var body: some View {
        Label {
            Text("\(count) changes waiting to sync")
        } icon: {
            Image(systemName: "icloud.and.arrow.up")
        }
        .font(.footnote)
        .foregroundStyle(Color.textSecondary)
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        // As the notice above: a capsule on one line, and no round ends
        // cutting into the text when it takes several.
        .floatingGlass(in: RoundedRectangle(cornerRadius: 15, style: .continuous))
        .padding(.horizontal, 12)
        .accessibilityElement(children: .combine)
    }
}

extension View {
    fileprivate func syncStatus() -> some View {
        modifier(SyncStatusModifier())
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
