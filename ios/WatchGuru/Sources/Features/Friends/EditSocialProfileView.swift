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
    @State private var isSaving = false
    @State private var failure: APIFailure?

    private var creating: Bool { state.value?.profile == nil }

    /// Whether this save must carry an agreement to the guidelines.
    private var needsAgreement: Bool { state.value?.profile?.guidelinesAccepted != true }

    private var canSave: Bool {
        !isSaving && handle.count >= 3
            && !name.trimmingCharacters(in: .whitespaces).isEmpty
            && (!needsAgreement || accepted)
    }

    var body: some View {
        Group {
            switch state {
            case .content(let status), .refreshing(let status):
                form(status)
            case .failed(let failure):
                FailureView(failure: failure) { Task { await load() } }
            case .loading, .empty:
                ProgressView()
            }
        }
        .navigationTitle(creating ? Text("Create your profile") : Text("Edit profile"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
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
        .screenView("friends/edit")
    }

    private func form(_ status: SocialStatusResponse) -> some View {
        Form {
            Section {
                HStack(spacing: 2) {
                    Text(verbatim: "@").foregroundStyle(.secondary)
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
                    Text("3 to 30 letters, numbers or underscores. People find you by it.")
                    Text("Shown to other people. It doesn't have to be your real name.")
                }
            }

            Section {
                ForEach(WatchGuruAPI.Visibility.allCases, id: \.self) { option in
                    Button {
                        visibility = option
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(option.label).foregroundStyle(.primary)
                                Text(option.detail).font(.footnote).foregroundStyle(.secondary)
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
                    Text(failure.socialMessage).foregroundStyle(.red)
                }
            }
        }
        .onChange(of: handle) { failure = nil }
        .onChange(of: name) { failure = nil }
    }

    private func load() async {
        do {
            let status = try await session.client.socialStatus()
            if let own = status.profile {
                handle = own.handle
                name = own.name
                visibility = own.visibility
                shareWatching = own.shareWatching
            }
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
                shareWatching: shareWatching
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
