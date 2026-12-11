import SwiftUI
import WatchGuruAPI

/// Makes a list, or changes an existing one's name and description: a short
/// form in a sheet, as Reminders names a new list.
struct ListEditorView: View {
    /// The list being changed; nil to make a new one.
    let existing: ListDetailResponse?
    /// The list as saved, after the sheet closes.
    let saved: (ListDetailResponse) -> Void

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var description = ""
    @State private var saving = false
    @State private var failure: APIFailure?
    @FocusState private var nameFocused: Bool

    private static let nameLimit = 100
    private static let descriptionLimit = 500

    private var trimmedName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $name)
                        .focused($nameFocused)
                        .submitLabel(.done)
                        .onSubmit(save)
                        .onChange(of: name) { name = TextLimit.clamp(name, to: Self.nameLimit) }
                    TextField("Description (optional)", text: $description, axis: .vertical)
                        .lineLimit(2...6)
                        .onChange(of: description) {
                            description = TextLimit.clamp(description, to: Self.descriptionLimit)
                        }
                }
            }
            .navigationTitle(existing == nil ? String(localized: "New list") : String(localized: "Edit list"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if saving {
                        ProgressView()
                    } else {
                        Button(existing == nil ? String(localized: "Create") : String(localized: "Save"), action: save)
                            .disabled(trimmedName.isEmpty)
                    }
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
            .interactiveDismissDisabled(saving)
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            name = existing?.name ?? ""
            description = existing?.description ?? ""
            nameFocused = true
        }
    }

    private func save() {
        guard !trimmedName.isEmpty, !saving else { return }
        saving = true
        Task {
            defer { saving = false }
            do throws(APIFailure) {
                let list: ListDetailResponse
                if let existing {
                    list = try await session.client.updateList(existing.id, name: trimmedName, description: description)
                } else {
                    let text = description.trimmingCharacters(in: .whitespacesAndNewlines)
                    list = try await session.client.createList(name: trimmedName, description: text.isEmpty ? nil : text)
                }
                dismiss()
                saved(list)
            } catch {
                failure = error
            }
        }
    }
}

/// The server counts a text's length in UTF-16 units, so an emoji counts
/// twice; cutting by characters alone let a long name through to a refusal.
enum TextLimit {
    static func clamp(_ text: String, to limit: Int) -> String {
        guard text.utf16.count > limit else { return text }
        var result = ""
        for character in text {
            guard result.utf16.count + String(character).utf16.count <= limit else { break }
            result.append(character)
        }
        return result
    }
}
