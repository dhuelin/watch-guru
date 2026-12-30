import GoogleSignIn
import SwiftUI
import WatchGuruAPI

@main
struct WatchGuruApp: App {

    /// Receives the APNs device token and tapped notifications.
    ///
    /// Neither can be awaited: UIKit hands them to delegates and nowhere else,
    /// so a SwiftUI app needs an adaptor. See `PushDelegate`.
    @UIApplicationDelegateAdaptor(PushDelegate.self) private var pushDelegate

    @State private var session = Session()
    /// Ad consent and the ads SDK, once per launch (docs/ADS.md).
    @State private var ads = AdsConsent()
    @AppStorage(Appearance.storageKey) private var appearance = Appearance.system
    @Environment(\.scenePhase) private var scenePhase

    /// The appearance actually applied: the user's choice, except on the
    /// welcome, which is always dark because the logo is drawn for it.
    private var effectiveAppearance: Appearance {
        switch session.signIn.state {
        case .signedOut, .signingIn, .failed: .dark
        case .checking, .signedIn: appearance
        }
    }

    init() {
        // Before anything can log. Firebase keeps the last launch's collection
        // switch, so it is set again here from the consent answer UMP stored,
        // and once more when this launch's consent step settles (AdsConsent).
        // Debug builds never start Firebase at all.
        UsageAnalytics.configure(storedConsent: AdsConsent.storedAnalyticsStatus())
        GestureTips.configure()
    }

    var body: some Scene {
        WindowGroup {
            Group {
                // A version the backend no longer serves shows nothing else
                // (#327): every other screen would fail one by one.
                if case .required(let storeURL) = session.update.need {
                    UpdateRequiredView(storeURL: storeURL)
                } else {
                    // Everything behind the token. Showing the tab bar first and
                    // then 401-ing on every screen would be a worse first launch
                    // than a sign-in screen.
                    switch session.signIn.state {
                    case .signedIn:
                        RootView()
                            .environment(session)
                            .environment(ads)
                    case .checking:
                        ProgressView()
                    case .signedOut, .signingIn, .failed:
                        SignInView(model: session.signIn, emailSignIn: session.update.emailSignIn)
                    }
                }
            }
            // A newer version is recommended: asked once per version (#327).
            // The URL is handed to the buttons when the alert appears, so a
            // tap never depends on the order SwiftUI clears the binding in;
            // both buttons dismiss, so the binding's setter does nothing.
            .alert(
                "Update available",
                isPresented: Binding(get: { session.update.recommendedStoreURL != nil }, set: { _ in }),
                presenting: session.update.recommendedStoreURL
            ) { storeURL in
                Button("Update") {
                    UIApplication.shared.open(storeURL)
                    session.update.dismissRecommendation()
                }
                Button("Not now", role: .cancel) { session.update.dismissRecommendation() }
            } message: { _ in
                Text("A newer version of Watch Guru is ready, with fixes and improvements.")
            }
            // At launch and each time the app comes back, at most hourly.
            .onChange(of: scenePhase, initial: true) { _, phase in
                if phase == .active {
                    Task { await session.update.checkIfDue() }
                    // The Settings app may have changed the permission.
                    Task { await session.notifications.cameBack() }
                }
            }
            // At the root, sign-in included, so the choice made in Profile
            // holds from the first frame of the next launch. The welcome is
            // the exception: it is always dark (see SignInView), status bar
            // included, so it overrides the choice until sign-in.
            .preferredColorScheme(effectiveAppearance.colorScheme)
            // Google's sign-in page returns to the app on the reversed client
            // id (CFBundleURLTypes in project.yml); the SDK finishes the
            // sign-in from that URL. watchguru:// links (the widget, #226)
            // open a title.
            .onOpenURL { url in
                if DeepLinks.isOurs(url) {
                    DeepLinks.shared.open(url)
                } else {
                    _ = GIDSignIn.sharedInstance.handle(url)
                }
            }
            // And on the windows themselves: what UIKit presents (share
            // sheets, the Safari sheet for Trakt sign-in, alerts) reads the
            // window's style, not SwiftUI's preference.
            .onChange(of: effectiveAppearance, initial: true) { _, appearance in
                for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
                    for window in scene.windows {
                        window.overrideUserInterfaceStyle = appearance.interfaceStyle
                    }
                }
            }
        }
    }
}

/// App-wide dependencies.
///
/// `@Observable` rather than a singleton so previews can hand a view a session
/// pointed at fixtures instead of the network.
///
/// `@MainActor` because it builds and wires `SignInModel`, which is main-actor
/// isolated, and because every view reads it on the main actor anyway. Without
/// it, complete concurrency checking rejects the init.
@Observable
@MainActor
final class Session {

    let client: WatchGuruClient
    /// The calls made without a session: sign-in, renewal, and the update check.
    let sessions: SessionClient
    /// Whether this app version is still served (#327).
    let update: AppUpdate
    let offline: OfflineClient
    let tokens: TokenStore
    let signIn: SignInModel
    /// Whether this phone hears of new episodes (#422).
    let notifications: Notifications

    /// Which services the user says they pay for. Held here rather than per
    /// screen because the picker writes it and the title screen reads it, and
    /// both must see the same value without either reloading.
    let myServices: MyServices

    /// Bumped whenever the profile changes in a way open screens must reflect.
    ///
    /// Streaming offers are per country and a title screen loads them once.
    /// Each tab keeps its own navigation stack, so without this, changing
    /// region in Profile and going back to an open title still shows the
    /// offers for the country the user just left — which is exactly what they
    /// went to Profile to fix. A counter rather than the region itself: what a
    /// screen needs is "reload", not a value it might mistake for the truth.
    var profileRevision = 0

    /// Bumped whenever an episode or film is marked, from any screen.
    ///
    /// Up Next and a title screen each hold their own copy of "the next
    /// episode". On an iPad both are on screen at once, and on a phone going
    /// back to Up Next after marking on a title screen showed it too: one pane
    /// still offering an episode the other had just recorded, so a second tap
    /// recorded it twice. Screens reload when this moves, skipping a change
    /// they made themselves.
    var watchRevision = 0

    /// The taste setup has closed with its last answers still on their way:
    /// until they have arrived, an empty Up Next is not yet known to be
    /// empty (#416).
    var libraryFilling = false

    /// Counts "Find something to watch" (#565): Search starts over then,
    /// rather than with the last search still in it.
    var freshSearches = 0

    /// Undo for marks, shared by every screen (#224).
    let undo = UndoCenter()

    /// Changes stored on the phone and not yet on the server, for the line
    /// at the bottom of each tab. Read on every return to the foreground.
    var pendingChanges = 0

    /// Changes that waited and were given up (#412): the server refused
    /// them, or kept failing on them for a day. Rare, and never silent:
    /// shown at the bottom of each tab until the person has seen it. The
    /// count is kept with the queue, so it is still owed after a run that
    /// nobody was there to see the end of.
    var lostChanges = 0

    /// The person has seen the notice.
    func lostChangesSeen() {
        lostChanges = 0
        Task { await offline.lostShown() }
    }

    /// Bumped after blocking somebody, so the lists and the feed behind the
    /// profile stop showing them without a pull to refresh.
    var socialRevision = 0

    /// Follow requests and recommendations waiting, for the badge on the
    /// Friends tab. Refreshed on every return to the foreground and whenever
    /// the Friends screen loads.
    var friendsBadge = 0

    /// What a run through the queue means for the screens.
    ///
    /// - Parameter lost: every change given up that the person has not been
    ///   told about, this run's included.
    private func synced(_ outcome: SyncEngine.Outcome, waiting: Int, lost: Int) {
        pendingChanges = waiting
        // What waited has reached the server, or never will: either way Up
        // Next, the Library and an open title no longer show what is true.
        // A run that moved nothing changes nothing.
        if outcome.sent > 0 || outcome.dropped > 0 { watchRevision += 1 }
        guard outcome.lost > 0 else { return }
        lostChanges = lost
        // Counted, never described: which change it was stays on the phone.
        // One code for all of them, so they are one entry in the console
        // rather than one for each count.
        CrashReporting.recordNonFatal("sync.lost", code: 0, count: outcome.lost)
    }

    /// Asks the server what is waiting in Friends. Quietly keeps the last
    /// count when it cannot.
    func refreshFriendsBadge() async {
        guard let status = try? await client.socialStatus() else { return }
        friendsBadge = Self.friendsBadge(status)
    }

    /// Requests waiting for an answer plus recommendations and likes not yet seen; 0
    /// without a profile, with Friends switched off, or for a hidden one.
    static func friendsBadge(_ status: SocialStatusResponse) -> Int {
        guard status.enabled, let own = status.profile, own.guidelinesAccepted, !own.hidden else { return 0 }
        return own.pendingRequests + own.unseenRecommendations + (own.unseenLikes ?? 0)
    }

    /// The profile's country code, once something has read it.
    ///
    /// Where-to-watch offers are for this country, and the section showing them
    /// says which one it is. The title screen fills it in if Profile has not,
    /// and Profile overwrites it whenever it loads or changes the region, so
    /// the name on a title screen follows the setting.
    var region: String?

    init(
        baseURL: URL = Session.defaultBaseURL,
        tokens: TokenStore = KeychainTokenStore()
    ) {
        self.tokens = tokens
        let sessions = SessionClient(baseURL: baseURL)
        self.sessions = sessions
        self.update = AppUpdate(sessions: sessions)
        let client = WatchGuruClient(
            baseURL: baseURL, tokens: tokens, sessions: sessions,
            // A renewal under way when the phone is locked is finished first.
            backgroundTime: { @Sendable in await BackgroundTime.begin(for: "session-renewal") }) // not copy
        self.client = client

        let store = FileOfflineStore()
        let myServices = MyServices(store: store)
        self.myServices = myServices
        let offline = OfflineClient(
            client: client,
            cache: SnapshotCache(store: store),
            queue: MutationQueue(store: store),
            onViewing: { ReviewPrompt().record() }
        )
        self.offline = offline
        let signIn = SignInModel(tokens: tokens, client: client, sessions: sessions)
        self.signIn = signIn
        let notifications = Notifications(client: client)
        self.notifications = notifications

        // When the refresh token is refused there is nothing left to try, and
        // the app has to say so rather than 401 quietly on every screen. The
        // client discovers this deep inside a request, so it needs a way back
        // out to the state the UI is gated on.
        Task { await client.setOnSessionLost { @Sendable in
            Task { @MainActor in
                signIn.sessionExpired()
                notifications.silence()
            }
        } }

        // Nothing of one person may be left for the next. The cached library is
        // their watch history in all but name, and the queue may hold changes
        // that would otherwise be replayed against whoever signs in next --
        // attributing one person's viewing to another.
        let forgetPerson: @MainActor () async -> Void = { [weak self] in
            // What they searched for (#227).
            UserDefaults.standard.removeObject(forKey: RecentSearches.key)
            // Which services somebody subscribes to is a fact about them, not
            // about the phone. On a shared device, leaving it would greet the
            // next user with the last one's subscriptions.
            myServices.clear()
            // The same for the country: the next user's offers are for theirs.
            self?.region = nil
            // The queue and the kept lists first, then what the sync line
            // said about them: a run that ended a moment ago must not put a
            // count back for the sign-in screen.
            await offline.clearLocalData()
            self?.pendingChanges = 0
            self?.lostChanges = 0
            // And whether they are in Friends, which the title screen remembers.
            await client.forgetSocialStatus()
        }

        let owner = DataOwner(store: store)
        owner.claim(tokens.tokens()?.accountId)

        signIn.onSignedOut = { @Sendable in
            Task { @MainActor in
                // Before the backend is told, which takes a network and a moment.
                notifications.silence()
                owner.forget()
                await forgetPerson()
            }
        }

        // A session that ended by itself leaves everything in place, for the
        // same person to come back to. Anybody else starts empty.
        signIn.onStarting = { session in
            await owner.handOver(to: session.accountId) {
                URLCache.shared.removeAllCachedResponses()
                ImageLoader.shared.clear()
                // Google's own record of the last person, as on sign-out.
                GIDSignIn.sharedInstance.signOut()
                await forgetPerson()
            }
        }

        // An undo changes what every screen shows, like a mark does.
        undo.onUndone = { [weak self] in self?.watchRevision += 1 }

        // A change queued offline shows in the sync line straight away.
        Task { await offline.setOnQueued { @Sendable [weak self] count in
            Task { @MainActor in self?.pendingChanges = count }
        } }

        // Every run through the queue, whoever started it (#412).
        Task { await offline.setOnSynced { @Sendable [weak self] outcome, waiting, lost in
            Task { @MainActor in self?.synced(outcome, waiting: waiting, lost: lost) }
        } }

        // What was given up in a run the app did not live to report.
        Task { @MainActor [weak self] in
            let lost = await offline.lostCount()
            if lost > 0 { self?.lostChanges = lost }
        }

        // A change made just before the app is left is sent or kept first.
        Task { await offline.setBackgroundTime { @Sendable in await BackgroundTime.begin(for: "offline-change") } }

        // Where this user's new-episode notifications go (#19). A token that
        // arrives after the prompt (from a title's bell, say) reaches the
        // server now, not on the next launch.
        PushTokens.shared.onNewToken = { [signIn] token in
            guard signIn.state == .signedIn else { return }
            await notifications.received(token)
        }
        PushTokens.shared.onAnswer = { [signIn] granted in
            guard signIn.state == .signedIn else { return }
            notifications.answered(granted)
        }

        // On every launch that has a session, and again after each sign-in.
        signIn.onSignedIn = { @Sendable in
            // Nothing remembered from whoever was signed in before.
            await client.forgetSocialStatus()
            await notifications.bringInLine()
        }

        // Before the token is cleared, because forgetting a device is an
        // authenticated call about the caller's own device. On a shared phone
        // this is what stops the next user being notified about the last one's
        // series.
        signIn.onSigningOut = { @Sendable in await notifications.unregister() }

        // A launch that is already signed in never passes through sign-in, so
        // it needs asking here. It never prompts: that waits until the user
        // has seen what the app is. A launch that is signed out, also after a
        // session that ended in the background, shows nothing of it.
        Task { @MainActor in
            if signIn.state == .signedIn {
                await signIn.onSignedIn?()
            } else {
                notifications.silence()
            }
        }
    }

    /// Where the API is.
    ///
    /// Defined once, in `WidgetSharing`, because the widget makes a request of
    /// its own and a widget pointed at a different host than the app is a bug
    /// that presents as an authentication problem.
    nonisolated static var defaultBaseURL: URL { WidgetSharing.defaultBaseURL }
}
