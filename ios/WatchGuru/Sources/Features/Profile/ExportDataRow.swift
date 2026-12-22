import SwiftUI

/// Settings → Data → Export my data (#329): the account's history, library,
/// lists and ratings as a ZIP of CSV files, handed to the share sheet so it
/// can go to Files, a mail or another app.
struct ExportDataRow: View {

    @Environment(Session.self) private var session
    @State private var exporting = false
    @State private var file: ShareItem?
    @State private var failure: APIFailure?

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
        .sheet(item: $file) { item in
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
            if case .unexpected(status: 429, _) = failure {
                Text("You just exported your data. Please try again in a few minutes.")
            } else {
                Text("Check your connection and try again.")
            }
        }
    }

    private func export() async {
        exporting = true
        defer { exporting = false }
        do {
            file = ShareItem(url: try await session.client.exportMyData())
        } catch {
            failure = error
        }
    }
}
