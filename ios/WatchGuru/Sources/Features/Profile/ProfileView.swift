import SwiftUI
import WatchGuruAPI

/// The signed-in user's profile.
///
/// Sign-in itself is issue #15: the app expects a token to be present already,
/// so every call returns 401 until that lands. Region and language are shown
/// because they are not cosmetic — region decides which streaming offers
/// appear, and language is passed through to TMDB.
struct ProfileView: View {

    @Environment(Session.self) private var session
    @Environment(AdsConsent.self) private var ads
    @State private var state: ViewState<UserResponse> = .loading
    @State private var confirmingDelete = false
    @State private var regionFailed = false
    @State private var isSavingRegion = false
    @AppStorage(Appearance.storageKey) private var appearance = Appearance.system
    @Environment(\.openURL) private var openURL

    var body: some View {
        Group {
            switch state {
            case .content(let user), .refreshing(let user):
                List {
                    Section {
                        HStack(spacing: 14) {
                            // The initials on the brand colour: an avatar
                            // without asking for a photo.
                            Text(PosterView.initials(of: user.displayName))
                                .font(.system(size: 24, weight: .bold))
                                .foregroundStyle(Color.onAccent)
                                .frame(width: 60, height: 60)
                                .background(Color.accentColor, in: Circle())
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(user.displayName).font(.title3.bold())
                                // A synthetic relay address is not shown: it is
                                // not something anyone can write to, and under the
                                // name it read as who the user is.
                                if let email = AccountIdentity.visibleEmail(user.email) {
                                    Text(email).font(.subheadline).foregroundStyle(.secondary)
                                }
                            }
                        }
                        .padding(.vertical, 4)
                    }
                    // Grouped by what each row is about, rather than one card
                    // of nine unrelated links.
                    Section("Your viewing") {
                        NavigationLink {
                            HistoryView()
                        } label: {
                            SettingsLabel("Viewing history", systemImage: "clock.arrow.circlepath", tint: .purple)
                        }
                        NavigationLink {
                            StatsView()
                        } label: {
                            SettingsLabel("Statistics", systemImage: "chart.bar.fill", tint: .blue)
                        }
                    }
                    Section {
                        // The region is the one preference here that changes
                        // what the app shows, so it is a control rather than a
                        // line of text.
                        NavigationLink {
                            RegionPickerView(currentRegion: user.region) { code in
                                Task { await setRegion(code) }
                            }
                        } label: {
                            LabeledContent {
                                Text(Regions.displayName(user.region))
                            } label: {
                                SettingsLabel("Region", systemImage: "globe.europe.africa.fill", tint: .green)
                            }
                        }
                        // Closed while a change is in flight. Two picks in a
                        // row would be two PATCHes that can answer out of
                        // order, leaving the server, this screen and the
                        // reload counter disagreeing about the country.
                        .disabled(isSavingRegion)
                        // Beside Region, because together they answer one
                        // question: region decides which offers exist, this
                        // decides which of them the user can already watch.
                        NavigationLink {
                            MyServicesView()
                        } label: {
                            SettingsLabel("My services", systemImage: "play.tv.fill", tint: .brown)
                        }
                    } header: {
                        Text("Where to watch")
                    } footer: {
                        Text("Streaming offers are shown for this country.")
                    }
                    Section("Connections") {
                        // One entry per server rather than a list behind
                        // another tap: somebody who runs Jellyfin does not want
                        // to read about Plex.
                        // Sign-in first, because it works without Plex Pass;
                        // the webhook is one tap further in for those who
                        // have it.
                        NavigationLink {
                            PlexAccountView()
                        } label: {
                            SettingsLabel("Connect Plex", systemImage: "server.rack", tint: .orange)
                        }
                        NavigationLink {
                            MediaServerView(service: "jellyfin")
                        } label: {
                            SettingsLabel("Connect Jellyfin", systemImage: "externaldrive.connected.to.line.below", tint: .indigo)
                        }
                        NavigationLink {
                            MediaServerView(service: "emby")
                        } label: {
                            SettingsLabel("Connect Emby", systemImage: "externaldrive.fill", tint: .mint)
                        }
                        NavigationLink {
                            TraktView()
                        } label: {
                            SettingsLabel("Connect Trakt", systemImage: "arrow.triangle.2.circlepath", tint: .red)
                        }
                    }
                    Section("Data") {
                        // Its own section below the connections: a live
                        // connection is the better answer for anyone who has
                        // one, and a file import is what is left for everybody
                        // else.
                        NavigationLink {
                            ImportView()
                        } label: {
                            SettingsLabel("Import a watch history", systemImage: "square.and.arrow.down.fill", tint: .teal)
                        }
                    }
                    Section {
                        // Its own screen rather than a switch here: there is a
                        // global setting and one per series, and a list of
                        // series does not belong on the profile screen.
                        NavigationLink {
                            NotificationSettingsView()
                        } label: {
                            SettingsLabel("Notifications", systemImage: "bell.badge.fill", tint: .pink)
                        }
                    }
                    Section {
                        // The language the app is actually showing, and a way
                        // to change it. iOS keeps a per-app language in the
                        // app's own page in Settings (since iOS 13), which is
                        // where Instagram and Spotify send people too: one system-wide answer, not a second picker
                        // here that could disagree with it. The account's
                        // stored language was shown before, but it is the
                        // server's default and not what the screens use.
                        Button {
                            openURL(URL(string: UIApplication.openSettingsURLString)!)
                        } label: {
                            // A tile like the rows above, from the redesign, and
                            // an arrow out of the app: it leaves for Settings.
                            LabeledContent {
                                HStack(spacing: 6) {
                                    Text(AppLanguage.displayName())
                                    Image(systemName: "arrow.up.forward.app")
                                        .accessibilityHidden(true)
                                }
                            } label: {
                                SettingsLabel("App language", systemImage: "character.bubble.fill", tint: .teal)
                            }
                        }
                        .tint(.primary)
                        // Read-only, and named rather than coded: "UTC" is
                        // what the server stores, not what a reader recognises.
                        LabeledContent("Time zone", value: AccountIdentity.timeZoneName(user.timeZone))
                        // The one preference here kept on the phone rather
                        // than the account, which is why it is a control
                        // among read-only lines.
                        appearancePicker
                    } header: {
                        Text("Preferences")
                    } footer: {
                        // iOS shows the Language row on the app's Settings
                        // page only when the phone has more than one preferred
                        // language, so the way to get it is said here.
                        Text("Opens Settings. If Language is missing there, add a second language under General > Language & Region.")
                    }
                    // Only where the law gives the user a say over ad consent
                    // after the first answer (EEA, UK, Switzerland): Google's
                    // consent tool decides, and elsewhere there is nothing to
                    // change. The privacy policy points here.
                    if ads.privacyOptionsRequired {
                        Section {
                            Button("Ad privacy settings") {
                                Task { await ads.showPrivacyOptions() }
                            }
                        } footer: {
                            Text("Change what you agreed to for ads.")
                        }
                    }
                    Section {
                        Button("Sign out") { session.signIn.signOut() }
                        Button("Delete account", role: .destructive) {
                            confirmingDelete = true
                        }
                    } footer: {
                        Text("Deleting your account removes your library, progress and history permanently.")
                    }
                    Section {
                        Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
                .screenBackground()
            case .failed(let failure):
                // Appearance stays reachable when the profile cannot load: it
                // is kept on the phone, and being offline is no reason to be
                // stuck with a theme.
                //
                // One list, so it scrolls like the loaded screen does and
                // nothing is cut off at large text sizes: the failure and its
                // Retry as a row of their own, then the picker.
                List {
                    Section {
                        FailureView(failure: failure) { Task { await load() } }
                            .frame(minHeight: 320)
                            .listRowBackground(Color.clear)
                    }
                    Section("Preferences") {
                        appearancePicker
                    }
                }
            case .loading:
                ProgressView()
            case .empty:
                EmptyView()
            }
        }
        .navigationTitle("Profile")
        .task { await load() }
        // Irreversible and cascading, so it asks first.
        .confirmationDialog(
            "Delete your account?",
            isPresented: $confirmingDelete,
            titleVisibility: .visible
        ) {
            Button("Delete account", role: .destructive) {
                Task { await session.signIn.deleteAccount() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes your library, progress and history permanently. It cannot be undone.")
        }
        .alert("Couldn't change your region", isPresented: $regionFailed) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Your region is unchanged. Please try again.")
        }
        // A delete that fails leaves the account intact and the user signed in,
        // so it is reported here rather than as a sign-in failure — which would
        // drop them onto the sign-in screen with their account still there.
        .alert(
            "Couldn't delete your account",
            isPresented: Binding(
                get: { session.signIn.accountError != nil },
                set: { if !$0 { session.signIn.accountError = nil } }
            )
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(session.signIn.accountError ?? "")
        }
        .screenView(.profile)
    }

    private var appearancePicker: some View {
        Picker("Appearance", selection: $appearance) {
            ForEach(Appearance.allCases) { option in
                Text(option.label).tag(option)
            }
        }
    }

    /// Changes which country's streaming offers the user is shown.
    ///
    /// Deliberately not optimistic. This screen is the only place the region
    /// is visible, so showing the new one before the server has taken it would
    /// leave someone believing they had changed it when they had not — and the
    /// symptom, offers for the wrong country, is exactly what they were trying
    /// to fix. What lands in the state is the server's own answer.
    private func setRegion(_ code: String) async {
        guard !isSavingRegion,
              let user = state.value,
              user.region.caseInsensitiveCompare(code) != .orderedSame else { return }

        isSavingRegion = true
        defer { isSavingRegion = false }

        state = .refreshing(user)
        do {
            // Hoisted rather than inlined into the case, as in load() below.
            let updated = try await session.client.updateProfile(UpdateProfile(region: code))
            state = .content(updated)
            session.region = updated.region
            // Any title screen still on a navigation stack is now showing
            // offers for the country the user just left.
            session.profileRevision += 1
        } catch {
            // The profile itself is still valid, so the screen keeps it: a
            // rejected PATCH is no reason to replace the sign-out button with
            // an error view.
            state = .content(user)
            regionFailed = true
        }
    }

    private func load() async {
        do {
            // See TitleDetailModel.load: inlining the await into the case
            // defeats the region based isolation checker.
            let profile = try await session.client.profile()
            state = .content(profile)
            session.region = profile.region
        } catch {
            state = .failed(error)
        }
    }
}
