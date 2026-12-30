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
    @State private var state: ViewState<UserResponse> = .loading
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
    @State private var bringingHistory = false
    /// The Friends profile, whose web page can be shared from here (#455);
    /// nil until read, and without one.
    @State private var friendsProfile: OwnSocialProfileResponse?
    @State private var editingFriendsProfile = false
    @State private var sharing: ShareItem?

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
                    // Not for "Only me", where the web page cannot be turned on.
                    if let own = friendsProfile, !own.hidden, own.visibility != .onlyMe {
                        Section { shareProfileRow(own) }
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
                                FavouritesShareButton(favourites: favourites)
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
                                Text("See your whole history")
                                    .foregroundStyle(Color.accentColor)
                            } else {
                                SettingsLabel("See your whole history", systemImage: "clock.arrow.circlepath", tint: .purple)
                            }
                        }
                    } header: {
                        Text("History")
                    }
                    Section {
                        Button {
                            tuningTaste = true
                        } label: {
                            SettingsLabel("Tune your taste", systemImage: "rectangle.stack.fill", tint: .pink)
                        }
                        .foregroundStyle(.primary)
                        // Here as well as in Settings: whoever comes from
                        // another app looks for it on the profile first (#455).
                        Button {
                            bringingHistory = true
                        } label: {
                            SettingsLabel("Bring your history", systemImage: "square.and.arrow.down.fill", tint: .teal)
                        }
                        .foregroundStyle(.primary)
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
                        AppearancePicker()
                    }
                }
            case .loading:
                ProfileSkeleton()
            case .empty:
                EmptyView()
            }
        }
        .navigationTitle("Profile")
        // Settings one tap away rather than under the profile: the profile
        // is about what the person watches, and the settings are visited
        // rarely. A gear at the top is where people look for them.
        .toolbar {
            if let user = state.value {
                ToolbarItem(placement: .primaryAction) {
                    NavigationLink {
                        SettingsView(user: user) { updated in state = .content(updated) }
                    } label: {
                        Label("Settings", systemImage: "gearshape")
                    }
                }
            }
        }
        .task { await load() }
        .navigationDestination(item: $openFavourite) { TitleDetailView(titleId: $0) }
        .sheet(isPresented: $editingFavourites) {
            NavigationStack {
                FavouritesEditor(initial: favourites ?? []) { favourites = $0 }
            }
        }
        .sheet(isPresented: $bringingHistory, onDismiss: { Task { await loadSummary() } }) {
            BringHistoryView()
        }
        .sheet(isPresented: $editingFriendsProfile, onDismiss: { Task { await loadFriendsProfile() } }) {
            NavigationStack { EditSocialProfileView() }
        }
        .shareSheet($sharing, counting: .profile)
        // On the screen rather than the row: a sheet hung on a List row can
        // lose its presenter when the row scrolls out of the lazy list.
        .fullScreenCover(isPresented: $tuningTaste) {
            TasteSetupView(firstStep: .picks) { tuningTaste = false }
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
        .screenView(.profile)
    }


    /// The way to hand on the profile's web page, or to the switch that makes
    /// one: until now both were behind the Friends tab's menu.
    @ViewBuilder
    private func shareProfileRow(_ own: OwnSocialProfileResponse) -> some View {
        if own.webProfile == true, let url = WebProfile.url(handle: own.handle) {
            Button {
                sharing = ShareItem(url: url)
            } label: {
                SettingsLabel("Share profile", systemImage: "square.and.arrow.up.fill", tint: .indigo)
            }
            .foregroundStyle(.primary)
        } else {
            Button {
                editingFriendsProfile = true
            } label: {
                SettingsLabel("Show my profile on the web", systemImage: "safari.fill", tint: .indigo)
            }
            .foregroundStyle(.primary)
        }
    }

    private func loadFriendsProfile() async {
        show(try? await session.client.recentSocialStatus())
    }

    /// A status that could not be read leaves the row as it is.
    private func show(_ status: SocialStatusResponse?) {
        guard let status else { return }
        friendsProfile = status.enabled ? status.profile : nil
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
                    .foregroundStyle(Color.textSecondary)
            }
            Spacer(minLength: 0)
            Image(systemName: "pencil")
                .font(.body.weight(.semibold))
                .foregroundStyle(.tertiary) // a11y: glyph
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
        await loadSummary()
    }

    private func loadSummary() async {
        // After the profile, and allowed to fail on their own: the settings
        // below them matter more than the figures, and must not wait or
        // vanish because of them. Kept on a failed refresh.
        // Side by side: neither waits on the other.
        let client = session.client
        async let freshStats = try? await client.stats(months: 1, period: .allTime)
        async let freshDiary = try? await client.history(page: 0, size: 5)
        async let freshFavourites = try? await client.favourites()
        async let freshStatus = try? await client.recentSocialStatus()
        if let fresh = await freshStats { stats = fresh }
        if let fresh = await freshDiary { diary = fresh }
        if let fresh = await freshFavourites { favourites = fresh }
        show(await freshStatus)
    }
}
