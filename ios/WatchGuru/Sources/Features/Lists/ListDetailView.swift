import SwiftUI
import WatchGuruAPI

/// One custom list (#256): its titles in the owner's order, each with an
/// optional note. Edit reorders and removes, as in Music's playlists; a swipe
/// removes one or writes its note.
struct ListDetailView: View {
    let route: ListRoute

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var model: ListDetailModel?
    @State private var editMode: EditMode = .inactive
    @State private var editingDetails = false
    @State private var confirmingDeletion = false
    @State private var editingNote: NoteTarget?
    @State private var confirmingShare = false
    @State private var confirmingStopSharing = false
    /// The link to hand to the share sheet once sharing has just been turned on.
    @State private var sharing: ShareItem?

    var body: some View {
        Group {
            if let model {
                content(model)
            } else {
                ProgressView()
            }
        }
        .navigationTitle(model?.list?.name ?? route.name)
        .navigationBarTitleDisplayMode(.large)
        .navigationDestination(for: ListTitleRoute.self) { route in
            TitleDetailView(titleId: route.titleId)
        }
        // Again on every return, so a change made from a title opened here
        // (Add to list on its page) shows when coming back.
        .task {
            if let model {
                await model.load()
            } else {
                let created = ListDetailModel(id: route.id, client: session.client)
                model = created
                await created.load()
            }
        }
    }

    @ViewBuilder
    private func content(_ model: ListDetailModel) -> some View {
        Group {
            switch model.state {
            case .loading:
                SkeletonList(style: .plain)
            case .failed(let failure):
                FailureView(failure: failure) { Task { await model.load() } }
            case .empty:
                EmptyView()
            case .content(let list), .refreshing(let list):
                items(list, model: model)
            }
        }
        .environment(\.editMode, $editMode)
        .toolbar {
            if let list = model.list {
                // A button of its own rather than EditButton: the toolbar
                // does not see the edit mode set on the list below it.
                if !list.items.isEmpty {
                    ToolbarItem(placement: .primaryAction) {
                        Button(editMode.isEditing ? String(localized: "Done") : String(localized: "Edit")) {
                            withAnimation { editMode = editMode.isEditing ? .inactive : .active }
                        }
                        .fontWeight(editMode.isEditing ? .semibold : .regular)
                    }
                }
                if !editMode.isEditing {
                    ToolbarItem(placement: .primaryAction) {
                        Menu {
                            Section {
                                if let token = list.shareToken, let url = DeepLinks.sharedListURL(token: token) {
                                    Button("Share list", systemImage: "square.and.arrow.up") {
                                        sharing = ShareItem(url: url)
                                    }
                                    Button("Stop sharing", systemImage: "person.crop.circle.badge.xmark", role: .destructive) {
                                        confirmingStopSharing = true
                                    }
                                } else {
                                    Button("Share list…", systemImage: "square.and.arrow.up") { confirmingShare = true }
                                }
                            }
                            Button("Edit name and description", systemImage: "pencil") { editingDetails = true }
                            Button("Delete list", systemImage: "trash", role: .destructive) { confirmingDeletion = true }
                        } label: {
                            Label("More", systemImage: "ellipsis.circle")
                        }
                    }
                }
            }
        }
        .sheet(isPresented: $editingDetails) {
            ListEditorView(existing: model.list) { model.replace($0) }
        }
        .sheet(item: $editingNote) { target in
            ListNoteEditor(item: target.item) { note in
                Task { await model.setNote(note, titleId: target.item.titleId) }
            }
        }
        // Removing the last title in edit mode would leave no way out of it.
        .onChange(of: model.list?.items.isEmpty) {
            if model.list?.items.isEmpty == true { editMode = .inactive }
        }
        // Asked once, the first time: from then on the link is in the menu.
        .alert("Share this list?", isPresented: $confirmingShare) {
            Button("Share") {
                Task {
                    if let token = await model.setShared(true)?.shareToken,
                       let url = DeepLinks.sharedListURL(token: token) {
                        sharing = ShareItem(url: url)
                    }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Anyone signed in to Watch Guru who has the link can see this list, its notes, and your Friends name and handle. You can stop sharing at any time.")
        }
        .shareSheet($sharing, counting: .list)
        .confirmationDialog("Stop sharing this list?", isPresented: $confirmingStopSharing, titleVisibility: .visible) {
            Button("Stop sharing", role: .destructive) {
                Task { await model.setShared(false) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The link stops working for everyone who has it. Sharing again makes a new link.")
        }
        .confirmationDialog(
            String(localized: "Delete \(model.list?.name ?? route.name)?"),
            isPresented: $confirmingDeletion,
            titleVisibility: .visible
        ) {
            Button("Delete list", role: .destructive) {
                Task { await model.delete() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The titles stay in your library.")
        }
        .alert(
            model.failure?.title ?? "",
            isPresented: Binding(get: { model.failure != nil }, set: { if !$0 { model.failure = nil } }),
            presenting: model.failure
        ) { _ in
            Button("OK", role: .cancel) {}
        } message: { failure in
            Text(failure.message)
        }
        .onChange(of: model.deleted) { if model.deleted { dismiss() } }
        .sensoryFeedback(.success, trigger: model.deleted)
    }

    @ViewBuilder
    private func items(_ list: ListDetailResponse, model: ListDetailModel) -> some View {
        if list.items.isEmpty {
            ContentUnavailableView {
                Label("No titles yet", systemImage: "text.badge.plus")
            } description: {
                Text("Choose Add to list on a title's page, or touch and hold a title in your library.")
            } actions: {
                FindSomethingButton()
            }
            .pullToRefresh { await model.load() }
        } else {
            List {
                if let description = list.description, !description.isEmpty {
                    Text(verbatim: description)
                        .font(.subheadline)
                        .foregroundStyle(Color.textSecondary)
                        .listRowSeparator(.hidden)
                }
                ForEach(list.items, id: \.titleId) { item in
                    NavigationLink(value: ListTitleRoute(titleId: item.titleId)) {
                        ListItemRow(item: item)
                    }
                    // Trailing only: the leading edge belongs to going back.
                    .swipeActions(edge: .trailing) {
                        Button("Remove", systemImage: "minus.circle", role: .destructive) {
                            Task { await model.remove(titleIds: [item.titleId]) }
                        }
                        .tint(Color.negativeFill)
                        Button("Note", systemImage: "text.bubble") { editingNote = NoteTarget(item: item) }
                            .tint(.indigo)
                    }
                    .contextMenu {
                        Button(
                            item.note == nil ? LocalizedStringKey("Add note") : LocalizedStringKey("Edit note"),
                            systemImage: "text.bubble"
                        ) {
                            editingNote = NoteTarget(item: item)
                        }
                        Button("Remove from list", systemImage: "minus.circle", role: .destructive) {
                            Task { await model.remove(titleIds: [item.titleId]) }
                        }
                    }
                }
                .onMove { source, destination in
                    model.move(from: source, to: destination)
                }
                .onDelete { offsets in
                    let ids = offsets.map { list.items[$0].titleId }
                    Task { await model.remove(titleIds: ids) }
                }
                Text("\(list.items.count) titles")
                    .font(.footnote)
                    .foregroundStyle(Color.textSecondary)
                    .frame(maxWidth: .infinity)
                    .listRowSeparator(.hidden, edges: .bottom)
                    .moveDisabled(true)
                    .deleteDisabled(true)
            }
            .listStyle(.plain)
            .screenBackground()
            .pullToRefresh { await model.load() }
        }
    }
}

/// A link for the share sheet, as a sheet item.
struct ShareItem: Identifiable {
    let url: URL
    /// What is shared instead of the bare link, with the link in it.
    var text: String?
    var id: URL { url }
}

extension View {
    /// The system share sheet for a link, counting a `share` only when a
    /// target was picked (docs/ANALYTICS.md): `ShareLink` cannot say whether
    /// the sheet was cancelled.
    func shareSheet(_ item: Binding<ShareItem?>, counting content: UsageAnalytics.ShareContent) -> some View {
        sheet(item: item) { item in
            ActivitySheet(items: [item.text ?? item.url]) { UsageAnalytics.log(.share(content)) }
                .presentationDetents([.medium, .large])
                .ignoresSafeArea()
        }
    }
}

/// The system share sheet, for a link that only exists after a tap: ShareLink
/// needs its item up front.
struct ActivitySheet: UIViewControllerRepresentable {
    let items: [Any]
    /// Called when the person shared to a target, not when they cancelled.
    var onShared: (() -> Void)?

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: items, applicationActivities: nil)
        let onShared = onShared
        controller.completionWithItemsHandler = { _, completed, _, _ in
            if completed { onShared?() }
        }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// A title whose note is being written. The generated item is not
/// Identifiable, so the sheet is keyed by the title.
struct NoteTarget: Identifiable {
    let item: ListItemResponse
    var id: Int64 { item.titleId }
}

/// A title on a list: its poster, name, kind and year, and the owner's note.
struct ListItemRow: View {
    let item: ListItemResponse

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            PosterView(url: item.posterUrl.flatMap(URL.init(string:)), title: item.title)
                .frame(width: 44)
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: item.title)
                    .font(.body.weight(.semibold))
                    .lineLimit(2)
                Text(verbatim: kindAndYear)
                    .font(.subheadline)
                    .foregroundStyle(Color.textSecondary)
                if let note = item.note {
                    Text(verbatim: note)
                        .font(.subheadline)
                        .foregroundStyle(Color.textSecondary)
                        .italic()
                        .lineLimit(3)
                }
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }

    private var kindAndYear: String {
        let kind: String? = switch item.titleType {
        case .movie: String(localized: "Film")
        case .tvSeries: String(localized: "TV series")
        case .unknownDefaultOpenApi: nil
        }
        return [kind, item.year.map { "\($0)" }].compactMap { $0 }.joined(separator: " · ")
    }
}

/// The note on one title of a list, in a small sheet.
struct ListNoteEditor: View {
    let item: ListItemResponse
    let save: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var note = ""
    @FocusState private var focused: Bool

    private static let limit = 500

    var body: some View {
        NavigationStack {
            Form {
                TextField("Why it's on the list", text: $note, axis: .vertical)
                    .lineLimit(3...8)
                    .focused($focused)
                    .onChange(of: note) { note = TextLimit.clamp(note, to: Self.limit) }
            }
            .navigationTitle(Text(verbatim: item.title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        save(note.trimmingCharacters(in: .whitespacesAndNewlines))
                        dismiss()
                    }
                }
            }
        }
        .presentationDetents([.medium])
        .onAppear {
            note = item.note ?? ""
            focused = true
        }
    }
}
