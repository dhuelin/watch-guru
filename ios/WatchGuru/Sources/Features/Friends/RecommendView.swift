import SwiftUI
import WatchGuruAPI

/// Recommending a title to some of one's followers, with an optional note.
///
/// Only followers: a recommendation reaches people who chose to hear from the
/// sender. Presented from the title detail, where one decides a title is
/// worth passing on.
struct RecommendView: View {

    static let recipientsMax = 20
    static let noteMax = 200

    let titleId: Int64
    let titleName: String
    let ownHandle: String
    /// Called with how many people it went to, once the server has it.
    let sent: (Int) -> Void

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var followers: ViewState<[SocialUserResponse]> = .loading
    @State private var nextPage = 0
    @State private var exhausted = false
    @State private var selected: Set<String> = []
    @State private var note = ""
    @State private var isSending = false
    @State private var failure: String?

    var body: some View {
        Form {
            Section {
                TextField("Add a note (optional)", text: $note)
                    .onChange(of: note) { _, value in
                        // Counted as the server counts, in Unicode scalars,
                        // and cut only between characters.
                        if value.unicodeScalars.count > Self.noteMax {
                            var cut = ""
                            for character in value {
                                if cut.unicodeScalars.count + character.unicodeScalars.count > Self.noteMax { break }
                                cut.append(character)
                            }
                            note = cut
                        }
                    }
                    .disabled(isSending)
            } footer: {
                HStack(alignment: .top) {
                    Text("Only people who follow you can receive it.")
                    Spacer()
                    Text(verbatim: "\(note.unicodeScalars.count) / \(Self.noteMax)").monospacedDigit()
                }
            }
            Section {
                switch followers {
                case .loading:
                    ProgressView().frame(maxWidth: .infinity)
                case .failed(let failure):
                    Text(failure.socialMessage).foregroundStyle(.secondary)
                    Button("Retry") { Task { await load() } }
                case .empty:
                    Text("Nobody follows you yet. Once people follow you, you can recommend titles to them.")
                        .foregroundStyle(.secondary)
                case .content(let people), .refreshing(let people):
                    if selected.count >= Self.recipientsMax {
                        Text("You can choose up to \(Self.recipientsMax) people.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                    ForEach(Array(people.enumerated()), id: \.element.handle) { index, user in
                        Button { toggle(user.handle) } label: {
                            HStack {
                                PersonRow(user: user)
                                Spacer()
                                if selected.contains(user.handle) {
                                    Image(systemName: "checkmark").foregroundStyle(.tint)
                                }
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(isSending || (!selected.contains(user.handle) && selected.count >= Self.recipientsMax))
                        .accessibilityAddTraits(selected.contains(user.handle) ? .isSelected : [])
                        .onAppear {
                            if index >= people.count - 5 { Task { await loadMore() } }
                        }
                    }
                }
            }
        }
        .navigationTitle(Text("Recommend \(titleName)"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                if isSending {
                    ProgressView()
                } else {
                    Button("Send") { Task { await send() } }
                        .disabled(selected.isEmpty)
                }
            }
        }
        .task { await load() }
        // Not swiped away halfway through a send, whose outcome would then
        // have nowhere to go.
        .interactiveDismissDisabled(isSending)
        .alert(
            Text(verbatim: failure ?? ""),
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
    }

    private func toggle(_ handle: String) {
        if selected.contains(handle) {
            selected.remove(handle)
        } else if selected.count < Self.recipientsMax {
            selected.insert(handle)
        }
    }

    private func load() async {
        followers = .loading
        do {
            let page = try await session.client.followers(handle: ownHandle, page: 0)
            nextPage = 1
            exhausted = page.count < 50
            followers = page.isEmpty ? .empty : .content(page)
        } catch {
            followers = .failed(error)
        }
    }

    private func loadMore() async {
        guard let shown = followers.value, !exhausted else { return }
        exhausted = true
        guard let page = try? await session.client.followers(handle: ownHandle, page: nextPage) else {
            exhausted = false
            return
        }
        nextPage += 1
        exhausted = page.count < 50
        followers = .content(shown + page.filter { new in !shown.contains { $0.handle == new.handle } })
    }

    private func send() async {
        guard !selected.isEmpty, !isSending else { return }
        isSending = true
        defer { isSending = false }
        do {
            try await session.client.recommend(to: Array(selected), titleId: titleId, note: note)
            sent(selected.count)
            dismiss()
        } catch {
            failure = error.socialMessage
        }
    }
}
