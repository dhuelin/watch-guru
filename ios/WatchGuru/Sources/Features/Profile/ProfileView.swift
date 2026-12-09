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
    @State private var choosingRegion = false
    @State private var editingName = false
    @State private var nameDraft = ""
    @State private var nameFailed = false
    /// The figures under the header; nil until read, or when they could not be.
    @State private var stats: WatchStats?
    /// The last few viewings, newest first; nil until read.
    @State private var diary: [WatchEventResponse]?
    /// The favourite four; nil until read, or when they could not be.
    @State private var favourites: [FavouriteTitleResponse]?
    @State private var editingFavourites = false
    @State private var openFavourite: Int64?
    @State private var tuningTaste = false
    @AppStorage(Appearance.storageKey) private var appearance = Appearance.system
    @Environment(\.openURL) private var openURL

    var body: some View {
        Group {
            switch state {
            case .content(let user), .refreshing(let user):
                List {
                    Section {
                        // The whole card is the way to change the name: Sign
                        // in with Apple hands it over only once, and when that
                        // moment is missed there is no other way to fix it.
                        Button {
                            nameDraft = AccountIdentity.isPlaceholderName(user.displayName) ? "" : user.displayName
                            editingName = true
                        } label: {
                            accountHeader(user)
                        }
                        .accessibilityHint("Changes your name")
                    }
                    // What the person has watched, before any settings: the
                    // figures (opening the statistics) and the latest diary
                    // entries (opening the whole history).
                    Section {
                        // Not for a new account: four zeroes read as broken.
                        if let stats, stats.totalEpisodeViewings + stats.totalMovieViewings > 0 {
                            NavigationLink {
                                StatsView()
                            } label: {
                                ProfileStatsStrip(stats: stats)
                            }
                            .accessibilityHint("Opens your statistics")
                        } else {
                            NavigationLink {
                                StatsView()
                            } label: {
                                SettingsLabel("Statistics", systemImage: "chart.bar.fill", tint: .blue)
                            }
                        }
                    }
                    if let favourites {
                        Section {
                            FavouriteFourRow(
                                favourites: favourites,
                                open: { openFavourite = $0 },
                                edit: { editingFavourites = true }
                            )
                            .padding(.vertical, 4)
                        } header: {
                            HStack {
                                Text("Favourite four")
                                Spacer()
                                Button("Edit") { editingFavourites = true }
                                    .font(.subheadline.weight(.semibold))
                                    .textCase(nil)
                            }
                        }
                    }
                    Section {
                        if let diary, !diary.isEmpty {
                            ForEach(diary, id: \.id) { event in
                                NavigationLink {
                                    TitleDetailView(titleId: event.titleId)
                                } label: {
                                    DiaryRow(event: event)
                                }
                            }
                        }
                        NavigationLink {
                            HistoryView()
                        } label: {
                            if let diary, !diary.isEmpty {
                                Text("See your whole diary")
                                    .foregroundStyle(Color.accentColor)
                            } else {
                                SettingsLabel("Viewing history", systemImage: "clock.arrow.circlepath", tint: .purple)
                            }
                        }
                    } header: {
                        Text("Diary")
                    }
                    Section {
                        Button {
                            tuningTaste = true
                        } label: {
                            SettingsLabel("Tune your taste", systemImage: "rectangle.stack.fill", tint: .pink)
                        }
                        .foregroundStyle(.primary)
                    }
                    Section {
                        // The region is the one preference here that changes
                        // what the app shows, so it is a control rather than a
                        // line of text.
                        Button {
                            choosingRegion = true
                        } label: {
                            LabeledContent {
                                HStack(spacing: 6) {
                                    Text(verbatim: Regions.flag(user.region))
                                        .accessibilityHidden(true)
                                    Text(Regions.displayName(user.region))
                                    Image(systemName: "chevron.up.chevron.down")
                                        .font(.footnote.weight(.semibold))
                                        .accessibilityHidden(true)
                                }
                                .foregroundStyle(.secondary)
                            } label: {
                                SettingsLabel("Region", systemImage: "globe.europe.africa.fill", tint: .green)
                            }
                        }
                        .foregroundStyle(.primary)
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
        .navigationDestination(item: $openFavourite) { TitleDetailView(titleId: $0) }
        .sheet(isPresented: $editingFavourites) {
            NavigationStack {
                FavouritesEditor(initial: favourites ?? []) { favourites = $0 }
            }
        }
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
        // On the screen rather than the row: a sheet hung on a List row can
        // lose its presenter when the row scrolls out of the lazy list.
        .fullScreenCover(isPresented: $tuningTaste) {
            TasteSetupView(firstStep: .picks) { tuningTaste = false }
        }
        .sheet(isPresented: $choosingRegion) {
            RegionPickerView(currentRegion: state.value?.region ?? "") { code in
                Task { await setRegion(code) }
            }
        }
        .alert("Your name", isPresented: $editingName) {
            TextField("Name", text: $nameDraft)
                .textContentType(.name)
                .textInputAutocapitalization(.words)
            Button("Cancel", role: .cancel) {}
            Button("Save") {
                Task { await setName(nameDraft) }
            }
            .disabled(AccountIdentity.cleanName(nameDraft) == nil)
        } message: {
            Text("Shown on your profile. Your Friends profile has its own name.")
        }
        .alert("Couldn't change your name", isPresented: $nameFailed) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Your name is unchanged. Please try again.")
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

    private func accountHeader(_ user: UserResponse) -> some View {
        let placeholder = AccountIdentity.isPlaceholderName(user.displayName)
        return HStack(spacing: 14) {
            // The initials on the brand colour: an avatar without asking for
            // a photo.
            Text(PosterView.initials(of: user.displayName))
                .font(.system(size: 24, weight: .bold))
                .foregroundStyle(Color.onAccent)
                .frame(width: 60, height: 60)
                .background(Color.accentColor, in: Circle())
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                // An account Apple never gave a name to says so and invites
                // one, rather than greeting the user as "Watch Guru user".
                Text(placeholder ? String(localized: "Add your name") : user.displayName)
                    .font(.title3.bold())
                    .foregroundStyle(placeholder ? Color.accentColor : Color.primary)
                // A relay address is not shown: it is not something the user
                // recognises, and under the name it read as who they are.
                // How they signed in is what they would recognise instead.
                Text(AccountIdentity.visibleEmail(user.email) ?? String(localized: "Signed in with Apple"))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            Image(systemName: "pencil")
                .font(.body.weight(.semibold))
                .foregroundStyle(.tertiary)
                .accessibilityHidden(true)
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }

    /// Saves a new display name; on failure the old one stays and an alert
    /// says so, the same as a rejected region change.
    private func setName(_ draft: String) async {
        guard let name = AccountIdentity.cleanName(draft),
              let user = state.value,
              name != user.displayName else { return }
        state = .refreshing(user)
        do {
            let updated = try await session.client.updateProfile(UpdateProfile(displayName: name))
            state = .content(updated)
        } catch {
            state = .content(user)
            nameFailed = true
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
            return
        }
        // After the profile, and allowed to fail on their own: the settings
        // below them matter more than the figures, and must not wait or
        // vanish because of them. Kept on a failed refresh.
        // Side by side: neither waits on the other.
        let client = session.client
        async let freshStats = try? await client.stats(months: 1, period: .allTime)
        async let freshDiary = try? await client.history(page: 0, size: 5)
        async let freshFavourites = try? await client.favourites()
        if let fresh = await freshStats { stats = fresh }
        if let fresh = await freshDiary { diary = fresh }
        if let fresh = await freshFavourites { favourites = fresh }
    }
}
