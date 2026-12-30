import SwiftUI
import WatchGuruAPI

/// Creating the social profile, or changing it. Shown as a sheet.
///
/// Nothing is filled in from the account. The sign-in name is usually a legal
/// name, and putting it in front of strangers is a choice the user makes by
/// typing it, not a default they have to notice and undo.
struct EditSocialProfileView: View {

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    @State private var state: ViewState<SocialStatusResponse> = .loading
    @State private var handle = ""
    @State private var name = ""
    @State private var visibility: WatchGuruAPI.Visibility = .approved
    @State private var accepted = false
    @State private var shareWatching = false
    @State private var webProfile = false
    @State private var isSaving = false
    @State private var failure: APIFailure?
    /// What the server says about the handle as typed, once it has paused.
    @State private var handleCheck: HandleCheckResponse.Result?
    /// The form as loaded, to tell whether closing it would lose anything.
    @State private var original: Snapshot?
    @State private var confirmingDiscard = false
    /// The profile's web address, while the share sheet is up.
    @State private var sharing: ShareItem?

    private struct Snapshot: Equatable {
        var handle: String
        var name: String
        var visibility: WatchGuruAPI.Visibility
        var shareWatching: Bool
        var webProfile: Bool
    }

    private var current: Snapshot {
        Snapshot(handle: handle, name: name, visibility: visibility, shareWatching: shareWatching,
                 webProfile: webProfile)
    }

    private var hasChanges: Bool { original.map { $0 != current } ?? false }

    private var creating: Bool { state.value?.profile == nil }

    /// Whether this save must carry an agreement to the guidelines.
    private var needsAgreement: Bool { state.value?.profile?.guidelinesAccepted != true }

    private var canSave: Bool {
        !isSaving && Self.complete(handle: handle, check: handleCheck, name: name, visibility: visibility)
            && (!needsAgreement || accepted)
    }

    /// Whether the server could take it as it stands. A visibility this build
    /// does not know (#438) cannot be sent: one has to be chosen.
    static func complete(
        handle: String, check: HandleCheckResponse.Result?, name: String, visibility: WatchGuruAPI.Visibility
    ) -> Bool {
        handle.count >= 3
            && check != .taken && check != .invalid && check != .notAllowed
            && !name.trimmingCharacters(in: .whitespaces).isEmpty
            && visibility != .unknownDefaultOpenApi
    }

    var body: some View {
        Group {
            switch state {
            case .content(let status), .refreshing(let status):
                form(status)
            case .failed(let failure):
                FailureView(failure: failure) { Task { await load() } }
            case .loading, .empty:
                FormSkeleton()
            }
        }
        .navigationTitle(creating ? Text("Create your profile") : Text("Edit profile"))
        .shareSheet($sharing, counting: .profile)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") {
                    if hasChanges { confirmingDiscard = true } else { dismiss() }
                }
                .confirmationDialog("Discard your changes?", isPresented: $confirmingDiscard,
                                    titleVisibility: .visible) {
                    Button("Discard changes", role: .destructive) { dismiss() }
                    Button("Keep editing", role: .cancel) {}
                }
            }
            ToolbarItem(placement: .confirmationAction) {
                if isSaving {
                    ProgressView()
                } else {
                    Button { Task { await save() } } label: {
                        creating ? Text("Create your profile") : Text("Save")
                    }
                        .disabled(!canSave)
                }
            }
        }
        .task { await load() }
        // A swipe down would lose the changes without asking.
        .interactiveDismissDisabled(hasChanges)
        // Checked once typing pauses, not on every key.
        .task(id: handle) {
            handleCheck = nil
            guard handle.count >= 3 else { return }
            try? await Task.sleep(for: .milliseconds(400))
            guard !Task.isCancelled else { return }
            handleCheck = try? await session.client.checkHandle(handle)
            // Said out loud too: the hint changes under the field, out of
            // VoiceOver's focus.
            if let message = handleCheckMessage {
                AccessibilityNotification.Announcement(message).post()
            }
        }
        .screenView(.friendsEdit)
    }

    private func form(_ status: SocialStatusResponse) -> some View {
        Form {
            Section {
                HStack(spacing: 2) {
                    Text(verbatim: "@").foregroundStyle(Color.textSecondary)
                    TextField("Handle", text: $handle)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .textContentType(.username)
                        .onChange(of: handle) { _, value in
                            let cleaned = EditSocialProfileView.cleanHandle(value)
                            if cleaned != value { handle = cleaned }
                        }
                }
                TextField("Name", text: $name)
                    .textContentType(.nickname)
                    .onChange(of: name) { _, value in
                        // Counted as the server counts, in code points.
                        if value.unicodeScalars.count > 50 {
                            name = EditSocialProfileView.prefix(value, scalars: 50)
                        }
                    }
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    handleHint
                    Text("3 to 30 letters, numbers or underscores. People find you by it.")
                    Text("Shown to other people. It doesn't have to be your real name.")
                }
            }

            Section {
                ForEach(WatchGuruAPI.Visibility.allCases.filter { $0 != .unknownDefaultOpenApi }, id: \.self) { option in
                    Button {
                        visibility = option
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(option.label).foregroundStyle(.primary)
                                Text(option.detail).font(.footnote).foregroundStyle(Color.textSecondary)
                            }
                            Spacer()
                            if option == visibility {
                                Image(systemName: "checkmark").foregroundStyle(.tint)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .accessibilityAddTraits(option == visibility ? .isSelected : [])
                }
            } header: {
                Text("Who can follow you")
            } footer: {
                if visibility == .unknownDefaultOpenApi {
                    Text("This version of Watch Guru doesn't know your current choice. Pick one here, or update the app.")
                }
                // Opening up answers every waiting request at once; say so
                // before it happens rather than after.
                if let own = status.profile, own.visibility != .everyone, visibility == .everyone,
                   own.pendingRequests > 0 {
                    Text("This accepts your waiting follow requests (\(own.pendingRequests)).")
                }
            }

            Section {
                Toggle("Share what I watch", isOn: $shareWatching)
            } header: {
                Text("What you watch")
            } footer: {
                Text("The people who follow you see the films and episodes you watch from now on, for 30 days. If anyone can follow you, anyone can see them. Imports and adult titles are never shared.")
            }

            Section {
                Toggle("Show my profile on the web", isOn: $webProfile)
                    .disabled(visibility == .onlyMe)
                // Once the page is saved as on, the link is one tap away.
                if webProfile, original?.webProfile == true, status.profile?.hidden != true,
                   let own = status.profile, let url = WebProfile.url(handle: own.handle) {
                    Button {
                        sharing = ShareItem(url: url)
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Label("Share profile", systemImage: "square.and.arrow.up")
                            Text(verbatim: url.absoluteString.replacingOccurrences(of: "https://", with: ""))
                                .font(.footnote)
                                .foregroundStyle(Color.textSecondary)
                        }
                    }
                }
            } header: {
                Text("On the web")
            } footer: {
                if visibility == .onlyMe {
                    Text("Not available with “Only me”. Choose who can follow you above.")
                } else {
                    Text("Anyone with the link can see a page with your name, handle, favourite four and totals on watchguru.moonwiselabs.com. If anyone can follow you and you share what you watch, the page shows that too. Search engines may list it.")
                }
            }

            if needsAgreement {
                Section {
                    Toggle("I agree to the community guidelines", isOn: $accepted)
                    if let url = URL(string: status.guidelinesUrl) {
                        Button("Read the guidelines") { openURL(url) }
                    }
                }
            }

            if let failure {
                Section {
                    Text(failure.socialMessage).foregroundStyle(Color.negative)
                }
            }
        }
        .onChange(of: handle) { failure = nil }
        .onChange(of: name) { failure = nil }
        // The server switches the page off with "Only me"; show it here first.
        .onChange(of: visibility) { _, value in
            if value == .onlyMe { webProfile = false }
        }
    }

    private var handleCheckMessage: String? {
        switch handleCheck {
        case .available: String(localized: "@\(handle) is available")
        case .taken: String(localized: "@\(handle) is taken")
        case .notAllowed: String(localized: "That handle isn't allowed")
        case .invalid: String(localized: "Use at least one letter")
        case .yours, .unknownDefaultOpenApi, nil: nil
        }
    }

    /// What the check said, worded for the person typing. Nothing while it
    /// is still out, or for the handle they already have.
    @ViewBuilder
    private var handleHint: some View {
        switch handleCheck {
        case .available:
            Label("@\(handle) is available", systemImage: "checkmark.circle.fill")
                .foregroundStyle(Color.positive)
        case .taken:
            Label("@\(handle) is taken", systemImage: "xmark.circle.fill")
                .foregroundStyle(Color.negative)
        case .notAllowed:
            Label("That handle isn't allowed", systemImage: "xmark.circle.fill")
                .foregroundStyle(Color.negative)
        case .invalid:
            Label("Use at least one letter", systemImage: "exclamationmark.circle.fill")
                .foregroundStyle(Color.caution)
        case .yours, .unknownDefaultOpenApi, nil:
            EmptyView()
        }
    }

    private func load() async {
        do {
            let status = try await session.client.socialStatus()
            if let own = status.profile {
                handle = own.handle
                name = own.name
                visibility = own.visibility
                shareWatching = own.shareWatching
                webProfile = own.webProfile ?? false
            }
            original = current
            state = .content(status)
        } catch {
            state = .failed(error)
        }
    }

    private func save() async {
        guard let status = state.value, canSave else { return }
        isSaving = true
        defer { isSaving = false }
        do {
            _ = try await session.client.saveSocialProfile(
                handle: handle,
                name: name.trimmingCharacters(in: .whitespaces),
                visibility: visibility,
                acceptedGuidelinesVersion: needsAgreement ? status.guidelinesVersion : nil,
                shareWatching: shareWatching,
                webProfile: webProfile && visibility != .onlyMe
            )
            dismiss()
        } catch {
            failure = error
        }
    }

    /// The longest run of whole characters from the start of `value` that
    /// holds at most `scalars` code points.
    nonisolated static func prefix(_ value: String, scalars: Int) -> String {
        var out = ""
        var used = 0
        for character in value {
            used += character.unicodeScalars.count
            if used > scalars { break }
            out.append(character)
        }
        return out
    }

    /// Lower case, and only what a handle may hold, as the user types: what
    /// they see is what others will find.
    nonisolated static func cleanHandle(_ value: String) -> String {
        let allowed = Set("abcdefghijklmnopqrstuvwxyz0123456789_")
        return String(value.lowercased().filter { allowed.contains($0) }.prefix(30))
    }
}
