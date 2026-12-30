import SwiftUI

/// "Bring your history", under an empty screen's message. The screen, not the
/// message, presents `BringHistoryView`: the first imported rows take the
/// message away.
struct BringHistoryButton: View {

    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text("Bring your history")
                .frame(minHeight: 44)
                .contentShape(.rect)
        }
        // Said, because the automatic style in a List row takes taps on the
        // whole row.
        .buttonStyle(.borderless)
    }
}

/// "Coming from TV Time, Trakt or Letterboxd?" (#254): one place that sends
/// somebody switching apps straight to the right import, before the taste
/// setup asks them to swipe through titles they have already logged elsewhere.
///
/// Every row opens a screen that already exists (the file import, Trakt); this
/// only says which one fits which app, and where that app's export lives.
struct BringHistoryView: View {

    @Environment(\.dismiss) private var dismiss
    @Environment(\.openLibrary) private var openLibrary

    var body: some View {
        NavigationStack {
            List {
                Section {
                    row("TV Time",
                        detail: "The files you exported before TV Time closed, or from TV Time Out",
                        systemImage: "tv.fill", tint: .brown) { ImportView(inSheet: true, source: .tvTime) }
                    row("Letterboxd",
                        detail: "“Export your data” in the settings on letterboxd.com, the ZIP as it is",
                        systemImage: "film.fill", tint: .mint) { ImportView(inSheet: true, source: .letterboxd) }
                    row("Trakt",
                        detail: "Connect your account; your history keeps syncing",
                        systemImage: "arrow.triangle.2.circlepath", tint: .red) { TraktView() } // a11y: glyph on a fill
                    row("IMDb, Netflix or a CSV file",
                        detail: "Export it from the site, then choose the file here",
                        systemImage: "doc.fill", tint: .gray) { ImportView(inSheet: true, source: .other) }
                } footer: {
                    Text("Start with everything you have already watched. A file shows what it adds before anything is saved.")
                }
            }
            .navigationTitle("Bring your history")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .environment(\.openLibrary, closeAndOpenLibrary)
    }

    /// From the end of an import the sheet goes first: the Library is behind
    /// it.
    private var closeAndOpenLibrary: (@MainActor () -> Void)? {
        guard let openLibrary else { return nil }
        return {
            dismiss()
            openLibrary()
        }
    }

    private func row<Destination: View>(
        _ title: LocalizedStringKey,
        detail: LocalizedStringKey,
        systemImage: String,
        tint: Color,
        @ViewBuilder destination: @escaping () -> Destination
    ) -> some View {
        NavigationLink {
            destination()
        } label: {
            SettingsLabel(title, detail: detail, systemImage: systemImage, tint: tint)
        }
    }
}
