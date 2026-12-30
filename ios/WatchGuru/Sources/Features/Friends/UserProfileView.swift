import SwiftUI
import WatchGuruAPI

/// Somebody's profile, and what one can do about them: follow, stop, remove
/// them as a follower, block, report.
///
/// Not optimistic. A follow can come back as a request rather than a follow,
/// and only the server knows which, so the button shows what the server said.
struct UserProfileView: View {

    let handle: String

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var state: ViewState<SocialProfileResponse> = .loading
    @State private var isBusy = false
    @State private var confirm: Confirm?
    @State private var reporting = false
    @State private var notice: String?
    /// What to say once the report sheet has gone: an alert raised while it
    /// is still up would never appear.
    @State private var afterReport: String?
    /// After a report went through, the alert also offers to block.
    @State private var offerBlock = false
    @State private var reported = false
    /// After a block from this screen, the alert offers to report too, the
    /// mirror of offerBlock. The screen closes once that is answered.
    @State private var offerReport = false
    @State private var blocked = false
    @State private var openList: PeopleListDestination?
    /// What they have watched lately, when they share it with the caller.
    @State private var watching: [FeedItemResponse]?
    /// One of the caller's own viewings whose likers are showing.
    @State private var likersOf: Int64?
    @State private var openTitle: Int64?

    private enum Confirm: Identifiable {
        case unfollow, cancelRequest, removeFollower, block
        var id: Self { self }
    }

    var body: some View {
        Group {
            switch state {
            case .content(let user), .refreshing(let user):
                content(user)
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .loading, .empty:
                ProfileSkeleton()
            }
        }
        .navigationTitle("@\(handle)")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { toolbar }
        .task { await load() }
        .navigationDestination(item: $openList) { destination in
            PeopleListView(kind: destination.kind, handle: destination.handle)
        }
        .navigationDestination(item: $openTitle) { TitleDetailView(titleId: $0) }
        .navigationDestination(item: $likersOf) { LikersView(viewingId: $0) }
        .confirmationDialog(
            confirmTitle,
            isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }),
            titleVisibility: .visible,
            presenting: confirm
        ) { choice in
            switch choice {
            case .unfollow:
                Button("Unfollow", role: .destructive) { Task { await unfollow() } }
            case .cancelRequest:
                Button("Cancel request", role: .destructive) { Task { await unfollow() } }
            case .removeFollower:
                Button("Remove follower", role: .destructive) { Task { await removeFollower() } }
            case .block:
                Button("Block", role: .destructive) { Task { await block(offeringReport: true) } }
            }
            Button("Cancel", role: .cancel) {}
        } message: { choice in
            switch choice {
            case .removeFollower: Text("They won't be told.")
            case .block:
                Text("You won't see each other or be able to follow each other, and any follows between you end. They won't be told.")
            case .unfollow, .cancelRequest: EmptyView()
            }
        }
        .sheet(isPresented: $reporting, onDismiss: {
            notice = afterReport
            afterReport = nil
            offerBlock = reported && !blocked
            reported = false
            // Blocked, and the report was cancelled: nothing left to say here.
            if blocked, notice == nil { dismiss() }
        }) {
            NavigationStack {
                ReportView(name: state.value?.name ?? handle) { reason, note in
                    await report(reason: reason, note: note)
                }
            }
        }
        .alert(
            Text(verbatim: notice ?? ""),
            isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })
        ) {
            // Reported, and still able to reach the caller: offer the one
            // step that stops it now, the way Instagram and Threads do.
            if offerReport {
                // Blocked: reporting as well is what tells the moderators.
                Button("Report \(displayName)", role: .destructive) {
                    offerReport = false
                    reporting = true
                }
                Button("Not now", role: .cancel) {
                    offerReport = false
                    dismiss()
                }
            } else if offerBlock {
                Button("Block \(displayName)", role: .destructive) {
                    offerBlock = false
                    Task { await block(offeringReport: false) }
                }
                Button("Not now", role: .cancel) { offerBlock = false }
            } else {
                // Blocked, the profile is no longer the caller's to see.
                Button("OK", role: .cancel) { if blocked { dismiss() } }
            }
        } message: {
            if offerReport {
                Text("Do you also want to report them? Reports go to our moderators, who check them within 24 hours.")
            }
        }
        .screenView(.friendsUser)
    }

    private var displayName: String { state.value?.name ?? handle }

    private var confirmTitle: Text {
        switch confirm {
        case .unfollow: Text("Unfollow \(displayName)?")
        case .cancelRequest: Text("Cancel request")
        case .removeFollower: Text("Remove \(displayName) as a follower?")
        case .block: Text("Block \(displayName)?")
        case nil: Text(verbatim: "")
        }
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        if let user = state.value, !user.isYou {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    if user.followsYou {
                        Button("Remove follower") { confirm = .removeFollower }
                    }
                    Button("Block") { confirm = .block }
                    Button("Report", role: .destructive) { reporting = true }
                } label: {
                    Label("More options", systemImage: "ellipsis.circle")
                }
            }
        }
    }

    private func content(_ user: SocialProfileResponse) -> some View {
        ScrollView {
            VStack(spacing: 12) {
                Avatar(name: user.name, handle: user.handle, size: 96)
                VStack(spacing: 2) {
                    Text(user.name).font(.title2.weight(.semibold)).multilineTextAlignment(.center)
                    Text("@\(user.handle)").foregroundStyle(Color.textSecondary)
                }
                .accessibilityElement(children: .combine)
                if user.requestedYou == true {
                    // Answered here too, not only from the requests list:
                    // opening the profile is how people decide.
                    VStack(spacing: 8) {
                        Text("\(user.name) asked to follow you.")
                            .font(.subheadline).multilineTextAlignment(.center)
                        HStack {
                            Button("Decline") {
                                Task {
                                    await act { try await session.client.declineFollowRequest(handle: handle) }
                                    await session.refreshFriendsBadge()
                                }
                            }
                            .buttonStyle(.bordered)
                            Button("Accept") {
                                Task {
                                    await act { try await session.client.acceptFollowRequest(handle: handle) }
                                    await session.refreshFriendsBadge()
                                }
                            }
                            .prominentAction()
                        }
                        .disabled(isBusy)
                    }
                    .padding()
                    .frame(maxWidth: .infinity)
                    .background(.tint.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
                }
                if user.followsYou {
                    // A label, not a control: there is nothing to tap.
                    Text("Follows you")
                        .font(.caption.weight(.medium))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(.tint.opacity(0.15), in: Capsule())
                }

                // A profile shown only because it follows the caller has no
                // counts to show: its owner chose only me.
                if user.canFollow || user.isYou {
                    HStack {
                        countButton(user.followers, label: "Followers", kind: .followers, user: user)
                        countButton(user.following, label: "Following", kind: .following, user: user)
                    }
                    .padding(.top, 4)
                }

                if user.isYou {
                    Text("This is you.").foregroundStyle(Color.textSecondary)
                } else {
                    // Without canFollow there is nothing to start, but a
                    // follow that already exists can still be undone.
                    if user.canFollow || user.followState != ._none {
                        FollowButton(state: user.followState) {
                            switch user.followState {
                            case ._none: Task { await follow() }
                            case .requested: confirm = .cancelRequest
                            case .following: confirm = .unfollow
                            case .unknownDefaultOpenApi: break
                            }
                        }
                        .disabled(isBusy)
                        .controlSize(.large)
                    }
                    if !user.canFollow {
                        Text("\(user.name) keeps their profile private. You can still block or report them from the menu.")
                            .font(.footnote).foregroundStyle(Color.textSecondary).multilineTextAlignment(.center)
                    } else if !user.connectionsVisible {
                        Text("Only \(user.name)'s approved followers can see these lists.")
                            .font(.footnote).foregroundStyle(Color.textSecondary).multilineTextAlignment(.center)
                    } else if user.requiresApproval && user.followState == ._none {
                        Text("\(user.name) approves new followers.")
                            .font(.footnote).foregroundStyle(Color.textSecondary).multilineTextAlignment(.center)
                    }
                }

                if let watching {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Recently watched")
                            .font(.headline)
                            .accessibilityAddTraits(.isHeader)
                        if watching.isEmpty {
                            Text("Nothing shared in the last 30 days.").foregroundStyle(Color.textSecondary)
                        } else {
                            ForEach(Array(watching.enumerated()), id: \.offset) { _, item in
                                FeedRow(
                                    item: item,
                                    openTitle: { openTitle = item.titleId },
                                    openLikers: user.isYou ? { likersOf = item.id } : nil
                                )
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.top, 16)
                }
            }
            .padding()
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private func countButton(_ value: Int, label: LocalizedStringKey, kind: PeopleListKind, user: SocialProfileResponse)
        -> some View {
        if user.connectionsVisible {
            Button {
                openList = PeopleListDestination(kind: kind, handle: user.handle)
            } label: {
                CountLabel(value: value, label: label)
            }
            .buttonStyle(.plain)
        } else {
            CountLabel(value: value, label: label)
        }
    }

    // MARK: - Actions

    private func load() async {
        do {
            let user = try await session.client.socialProfile(handle: handle)
            state = .content(user)
            // A follow accepted or ended changes whether this is open to the caller.
            watching = user.watchingVisible
                ? (try? await session.client.socialWatching(handle: handle, cursor: nil))?.items
                : nil
        } catch {
            // A reload after an action that fails keeps what is on screen;
            // only a first load turns into a failure screen.
            if state.value == nil { state = .failed(error) }
        }
    }

    /// Runs one action, then re-reads the profile: counts and list access
    /// change with a follow, and the server has them right.
    private func act(_ operation: () async throws -> Void) async {
        guard !isBusy else { return }
        isBusy = true
        defer { isBusy = false }
        do {
            try await operation()
            await load()
        } catch {
            notice = (error as? APIFailure)?.socialMessage
                ?? String(localized: "That didn't work. Please try again.")
        }
    }

    private func follow() async {
        await act { _ = try await session.client.follow(handle: handle) }
    }

    private func unfollow() async {
        await act { try await session.client.unfollow(handle: handle) }
    }

    private func removeFollower() async {
        await act { try await session.client.removeFollower(handle: handle) }
    }

    /// Blocked, the profile is no longer the caller's to see, so the screen
    /// closes: at once after a report, or once the offer to report as well
    /// is answered.
    private func block(offeringReport: Bool) async {
        guard !isBusy else { return }
        isBusy = true
        defer { isBusy = false }
        do {
            try await session.client.block(handle: handle)
            session.socialRevision += 1
            await session.refreshFriendsBadge()
            if offeringReport {
                blocked = true
                offerReport = true
                notice = String(localized: "\(displayName) is blocked")
            } else {
                dismiss()
            }
        } catch {
            notice = error.socialMessage
        }
    }

    private func report(reason: ReportReason, note: String) async -> Bool {
        do {
            try await session.client.report(handle: handle, reason: reason, note: note)
            afterReport = String(localized: "Thanks. We'll review this within 24 hours.")
            reported = true
            return true
        } catch {
            afterReport = error.socialMessage
            return false
        }
    }
}

/// Why, and optionally more. The reason is required: a report with none is
/// one a moderator has to guess at.
struct ReportView: View {

    let name: String
    let send: @MainActor (ReportReason, String) async -> Bool

    @Environment(\.dismiss) private var dismiss
    @State private var reason: ReportReason?
    @State private var note = ""
    @State private var isSending = false

    var body: some View {
        Form {
            Section {
                ForEach(ReportReason.allCases.filter { $0 != .unknownDefaultOpenApi }, id: \.self) { option in
                    Button {
                        reason = option
                    } label: {
                        HStack {
                            Text(option.label).foregroundStyle(.primary)
                            Spacer()
                            if option == reason {
                                Image(systemName: "checkmark").foregroundStyle(.tint)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .accessibilityAddTraits(option == reason ? .isSelected : [])
                }
            }
            Section {
                TextField("Anything else we should know? (optional)", text: $note, axis: .vertical)
                    .lineLimit(2...6)
                    .onChange(of: note) { _, value in
                        if value.count > 500 { note = String(value.prefix(500)) }
                    }
            }
        }
        .navigationTitle(Text("Report \(name)"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                if isSending {
                    ProgressView()
                } else {
                    Button("Send report") {
                        guard let reason else { return }
                        Task {
                            isSending = true
                            // Closed either way: a failure is reported on the
                            // profile, where the alert has room.
                            _ = await send(reason, note)
                            isSending = false
                            dismiss()
                        }
                    }
                    .disabled(reason == nil)
                }
            }
        }
    }
}
