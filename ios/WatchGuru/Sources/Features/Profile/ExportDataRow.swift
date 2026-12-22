import SwiftUI

/// Settings → Data → Export my data (#329): the account's history, library,
/// lists and ratings as a ZIP of CSV files, handed to the share sheet so it
/// can go to Files, a mail or another app.
struct ExportDataRow: View {

    @Environment(Session.self) private var session
    @State private var exporting = false
    @State private var file: ShareItem?
    @State private var failure: APIFailure?
    /// The saved ZIP, kept apart from `file`, which the sheet clears before
    /// its onDismiss runs.
    @State private var lastFile: URL?

    var body: some View {
        Button {
            Task { await export() }
        } label: {
            LabeledContent {
                if exporting { ProgressView() }
            } label: {
                SettingsLabel("Export my data", systemImage: "square.and.arrow.up.fill", tint: .blue)
            }
        }
        .tint(.primary)
        .disabled(exporting)
        // The generated client saved the ZIP in Caches; it goes once shared.
        .sheet(item: $file, onDismiss: removeFiles) { item in
            ActivitySheet(items: [item.url])
                .presentationDetents([.medium, .large])
                .ignoresSafeArea()
        }
        .alert("Couldn't export your data", isPresented: Binding(
            get: { failure != nil },
            set: { if !$0 { failure = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            switch failure {
            case .unexpected(status: 429, _)?:
                Text("You just exported your data. Please try again in a few minutes.")
            case .offline?:
                Text("Check your connection and try again.")
            default:
                Text("That didn't work. Please try again.")
            }
        }
    }

    private func removeFiles() {
        if let url = file?.url ?? lastFile {
            try? FileManager.default.removeItem(at: url)
        }
        lastFile = nil
    }

    private func export() async {
        exporting = true
        defer { exporting = false }
        do {
            let url = try await session.client.exportMyData()
            lastFile = url
            file = ShareItem(url: url)
        } catch {
            failure = error
        }
    }
}
