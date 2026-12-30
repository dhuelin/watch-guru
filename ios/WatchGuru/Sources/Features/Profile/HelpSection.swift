import SwiftUI
import WatchGuruAPI

/// Settings → Help & feedback (#328): ways to reach support, the policies,
/// the version, and the way into Diagnostics (#323).
struct HelpSection: View {

    let user: UserResponse

    @Environment(Session.self) private var session
    @Environment(\.openURL) private var openURL
    @AppStorage(Diagnostics.unlockedKey) private var diagnosticsUnlocked = false
    @State private var versionTaps = 0
    @State private var justUnlocked = false
    @State private var noMailApp = false

    static let privacyPolicy = URL(string: "https://watchguru.moonwiselabs.com/privacy")!
    static let website = URL(string: "https://watchguru.moonwiselabs.com")!

    private var showsDiagnostics: Bool {
        Diagnostics.alwaysAvailable || diagnosticsUnlocked
    }

    var body: some View {
        Section {
            Button {
                mail(subject: String(localized: "Question about Watch Guru"))
            } label: {
                SettingsLabel("Contact support", systemImage: "envelope.fill", tint: .blue)
            }
            Button {
                mail(subject: String(localized: "Problem with Watch Guru"))
            } label: {
                SettingsLabel("Report a problem", systemImage: "exclamationmark.bubble.fill", tint: .orange) // a11y: glyph on a fill
            }
            Button {
                mail(subject: String(localized: "Idea for Watch Guru"))
            } label: {
                SettingsLabel("Suggest a feature", systemImage: "lightbulb.fill", tint: .indigo)
            }
            // Apple's write-review page, as Apple asks, rather than the
            // rating prompt, which may not appear when a button is tapped.
            if let review = session.update.storeURL.flatMap(Self.writeReview) {
                Link(destination: review) {
                    SettingsLabel("Rate Watch Guru", systemImage: "star.fill", tint: .pink)
                }
            }
            Link(destination: Self.privacyPolicy) {
                SettingsLabel("Privacy policy", systemImage: "hand.raised.fill", tint: .gray)
            }
            Link(destination: Self.website) {
                SettingsLabel("Website", systemImage: "safari.fill", tint: .cyan)
            }
            if showsDiagnostics {
                NavigationLink {
                    DiagnosticsView(user: user)
                } label: {
                    SettingsLabel("Diagnostics", systemImage: "stethoscope", tint: .gray)
                }
            }
            LabeledContent("Version") {
                Text(verbatim: Diagnostics.versionAndBuild)
                    .textSelection(.enabled)
            }
            .contentShape(Rectangle())
            .onTapGesture(perform: tappedVersion)
        } header: {
            Text("Help & feedback")
        } footer: {
            Text("Mails go to support@moonwiselabs.com with the app version and your device model, so we can help faster.")
        }
        .tint(.primary)
        .alert("Diagnostics is now in Settings", isPresented: $justUnlocked) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("It shows how Watch Guru is set up on this device, to help find a problem.")
        }
        .alert("No mail app", isPresented: $noMailApp) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("The address has been copied. Write to support@moonwiselabs.com from any mail app.")
        }
    }

    /// The App Store page with `action=write-review`, which opens the review sheet.
    static func writeReview(_ store: URL) -> URL? {
        guard var components = URLComponents(url: store, resolvingAgainstBaseURL: false) else { return nil }
        let items = components.queryItems ?? []
        components.queryItems = items + [URLQueryItem(name: "action", value: "write-review")] // not copy
        return components.url
    }

    /// Seven taps on the version, as Android's developer options.
    private func tappedVersion() {
        guard !diagnosticsUnlocked else { return }
        versionTaps += 1
        if versionTaps >= Diagnostics.tapsToUnlock {
            diagnosticsUnlocked = true
            // A TestFlight build had it all along; there the taps only add
            // the button that tests a crash.
            justUnlocked = !Diagnostics.alwaysAvailable
        }
    }

    /// A mail to support with the version and device below the person's text.
    private func mail(subject: String) {
        guard let url = Diagnostics.mail(subject: subject, body: "\n\n" + Diagnostics.mailFooter) else { return }
        openURL(url) { accepted in
            if !accepted {
                UIPasteboard.general.string = Diagnostics.supportAddress
                noMailApp = true
            }
        }
    }
}
