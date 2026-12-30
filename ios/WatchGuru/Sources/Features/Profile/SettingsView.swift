import SwiftUI
import WatchGuruAPI

/// Everything on the profile that is a setting rather than about what the
/// person watches: where to watch, connections, data, notifications,
/// preferences and the account. Opened from the gear on the profile.
struct SettingsView: View {

    @Environment(Session.self) private var session
    @Environment(AdsConsent.self) private var ads
    @Environment(\.openURL) private var openURL
    @State private var user: UserResponse
    /// Tells the profile about a change made here, so it is current on the way back.
    private let changed: (UserResponse) -> Void
    @State private var confirmingDelete = false
    @State private var confirmingSignOut = false
    @State private var regionFailed = false
    @State private var isSavingRegion = false
    @State private var choosingRegion = false
    @AppStorage(CrashReporting.enabledKey) private var crashReportsEnabled = true

    init(user: UserResponse, changed: @escaping (UserResponse) -> Void) {
        _user = State(initialValue: user)
        self.changed = changed
    }

    /// Signing out deletes what has not been sent, so it says how much that is.
    private var signOutMessage: String {
        let stays = String(localized: "Your library stays on your account.")
        guard session.pendingChanges > 0 else { return stays }
        let lost = String(localized: "\(session.pendingChanges) changes have not synced yet and will be lost.")
        return "\(stays) \(lost)"
    }

    var body: some View {
        List {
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
                        .foregroundStyle(Color.textSecondary)
                    } label: {
                        SettingsLabel("Region", systemImage: "globe.europe.africa.fill", tint: .green) // a11y: glyph on a fill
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
                    SettingsLabel("Connect Plex", systemImage: "server.rack", tint: .orange) // a11y: glyph on a fill
                }
                NavigationLink {
                    MediaServerView(service: "jellyfin")
                } label: {
                    SettingsLabel("Connect Jellyfin", systemImage: "server.rack", tint: .indigo)
                }
                NavigationLink {
                    MediaServerView(service: "emby")
                } label: {
                    SettingsLabel("Connect Emby", systemImage: "server.rack", tint: .mint)
                }
                NavigationLink {
                    TraktView()
                } label: {
                    SettingsLabel("Connect Trakt", systemImage: "arrow.triangle.2.circlepath", tint: .red) // a11y: glyph on a fill
                }
            }
            Section {
                // Its own section below the connections: a live
                // connection is the better answer for anyone who has
                // one, and a file import is what is left for everybody
                // else.
                NavigationLink {
                    ImportView()
                } label: {
                    SettingsLabel("Import a watch history", systemImage: "square.and.arrow.down.fill", tint: .teal)
                }
                ExportDataRow()
            } header: {
                Text("Data")
            } footer: {
                Text("Export my data: a ZIP file with your history, library, lists and ratings, which Watch Guru and other apps can import.")
            }
            // Only once the backend can reach iPhones (#422).
            if session.notifications.isReachable {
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
                AppearancePicker()
            } header: {
                Text("Preferences")
            } footer: {
                // iOS shows the Language row on the app's Settings
                // page only when the phone has more than one preferred
                // language, so the way to get it is said here.
                Text("Opens Settings. If Language is missing there, add a second language under General > Language & Region.")
            }
            // Crash reports (#326): on by default, no consent needed because
            // a report holds no account and nothing watched; this is the way
            // out. Turning it off also deletes reports not yet sent.
            Section {
                Toggle(isOn: $crashReportsEnabled) {
                    SettingsLabel("Share crash reports", systemImage: "ladybug.fill", tint: .gray)
                }
                .onChange(of: crashReportsEnabled) { CrashReporting.apply() }
            } footer: {
                Text("When Watch Guru crashes or something goes wrong, a report helps fix it. It never includes your account or what you watch.")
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
            HelpSection(user: user)
            Section {
                Button("Sign out") {
                    confirmingSignOut = true
                    // What waits is sent if it can be, and the question then
                    // has less to say.
                    if session.pendingChanges > 0 { Task { await session.offline.sync() } }
                }
                // The end of the deletion signs out, and it must not be
                // whoever signs in next.
                .disabled(session.signIn.isDeletingAccount)
                .confirmationDialog(
                    "Sign out?", isPresented: $confirmingSignOut, titleVisibility: .visible
                ) {
                    Button("Sign out", role: .destructive) { session.signIn.signOut() }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text(signOutMessage)
                }
            }
            Section {
                Button(role: .destructive) {
                    confirmingDelete = true
                } label: {
                    if session.signIn.isDeletingAccount {
                        LabeledContent {
                            ProgressView().accessibilityHidden(true)
                        } label: {
                            Text("Deleting your account…")
                        }
                    } else {
                        Text("Delete account")
                    }
                }
                .disabled(session.signIn.isDeletingAccount)
            } footer: {
                Text("Deleting your account removes your library, progress and history permanently.")
            }
            Section {
                Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                    .font(.caption2)
                    .foregroundStyle(Color.textSecondary)
            }
        }
        .screenBackground()
        .navigationTitle("Settings")
        .task { await session.notifications.refreshReachable() }
        .navigationBarTitleDisplayMode(.inline)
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
        .sheet(isPresented: $choosingRegion) {
            RegionPickerView(currentRegion: user.region) { code in
                Task { await setRegion(code) }
            }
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
              user.region.caseInsensitiveCompare(code) != .orderedSame else { return }

        isSavingRegion = true
        defer { isSavingRegion = false }

        do {
            let updated = try await session.client.updateProfile(UpdateProfile(region: code))
            user = updated
            changed(updated)
            session.region = updated.region
            // Any title screen still on a navigation stack is now showing
            // offers for the country the user just left.
            session.profileRevision += 1
        } catch {
            regionFailed = true
        }
    }
}

/// Light, dark or the phone's setting; kept on the phone, not the account.
struct AppearancePicker: View {
    @AppStorage(Appearance.storageKey) private var appearance = Appearance.system

    var body: some View {
        Picker("Appearance", selection: $appearance) {
            ForEach(Appearance.allCases) { option in
                Text(option.label).tag(option)
            }
        }
    }
}
