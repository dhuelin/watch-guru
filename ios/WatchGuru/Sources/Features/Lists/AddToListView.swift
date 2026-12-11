import SwiftUI
import WatchGuruAPI

/// What "Add to list" is about: a title the server knows, and its name.
struct AddToListTarget: Identifiable {
    let titleId: Int64
    let name: String
    var id: Int64 { titleId }
}

/// Puts a title on lists or takes it off, as Music adds a song to a
/// playlist: every list with a tick where the title is on it already, and a
/// new list at the top. A tap changes one list at once; nothing waits for a
/// Save.
struct AddToListView: View {
    let target: AddToListTarget

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var lists: ViewState<[ListSummaryResponse]> = .loading
    /// Lists with a change on its way, so a second tap waits for the first.
    @State private var busy: Set<Int64> = []
    @State private var creating = false
    @State private var failure: APIFailure?
    @State private var changes = 0

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Button { creating = true } label: {
                        Label("New list", systemImage: "plus")
                    }
                }
                switch lists {
                case .loading:
                    ProgressView()
                        .frame(maxWidth: .infinity)
                        .listRowBackground(Color.clear)
                case .failed(let failure):
                    FailureView(failure: failure) { Task { await load() } }
                        .listRowBackground(Color.clear)
                case .empty:
                    EmptyView()
                case .content(let lists), .refreshing(let lists):
                    Section {
                        ForEach(lists, id: \.id) { list in
                            row(list)
                        }
                    }
                }
            }
            .navigationTitle("Add to list")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .sheet(isPresented: $creating) {
                ListEditorView(existing: nil) { made in
                    Task { await add(to: made.id) }
                }
            }
            .alert(
                failure?.title ?? "",
                isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } }),
                presenting: failure
            ) { _ in
                Button("OK", role: .cancel) {}
            } message: { failure in
                Text(failure.message)
            }
            .sensoryFeedback(.selection, trigger: changes)
        }
        .presentationDetents([.medium, .large])
        .task { await load() }
    }

    private func row(_ list: ListSummaryResponse) -> some View {
        let isOn = list.containsTitle == true
        return Button {
            Task { await toggle(list) }
        } label: {
            HStack {
                ListSummaryRow(list: list)
                Spacer()
                if busy.contains(list.id) {
                    ProgressView()
                } else if isOn {
                    Image(systemName: "checkmark")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .disabled(busy.contains(list.id))
        .accessibilityAddTraits(isOn ? .isSelected : [])
        .accessibilityHint(isOn ? Text("Takes the title off this list") : Text("Puts the title on this list"))
    }

    private func load() async {
        do {
            let loaded = try await session.client.lists(containing: target.titleId)
            lists = loaded.isEmpty ? .empty : .content(loaded)
        } catch {
            if lists.value == nil { lists = .failed(error) }
        }
    }

    private func toggle(_ list: ListSummaryResponse) async {
        guard !busy.contains(list.id) else { return }
        busy.insert(list.id)
        defer { busy.remove(list.id) }
        do {
            if list.containsTitle == true {
                try await session.client.removeFromList(list.id, titleId: target.titleId)
            } else {
                _ = try await session.client.addToList(list.id, titleId: target.titleId)
            }
            changes += 1
            // In place rather than reloaded: the server sorts by the latest
            // change, and a list jumping to the top under the finger would
            // make the next tap land on another one.
            if var current = lists.value, let index = current.firstIndex(where: { $0.id == list.id }) {
                let wasOn = current[index].containsTitle == true
                current[index].containsTitle = !wasOn
                current[index].itemCount += wasOn ? -1 : 1
                lists = .content(current)
            }
        } catch {
            failure = error
        }
    }

    /// A list just made gets the title at once: that is why it was made.
    private func add(to listId: Int64) async {
        do {
            _ = try await session.client.addToList(listId, titleId: target.titleId)
            changes += 1
        } catch {
            failure = error
        }
        await load()
    }
}
