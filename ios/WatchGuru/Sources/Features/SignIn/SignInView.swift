import AuthenticationServices
import SwiftUI

/// The screen shown when there is no usable token: the app's welcome.
///
/// Deliberately sparse. There is nothing to configure, and Apple and Google
/// need no account to be created first, so the only thing to do here is sign
/// in; email and password (#213) opens its own sheet. What it does have is
/// the brand: this is the first screen anyone sees, so it leads with the
/// logo, not a stock icon.
///
/// Always dark, whatever the appearance setting (`WatchGuruApp` forces it,
/// status bar included). The logo is drawn for a dark ground: its "watch" is
/// white.
///
/// The sign-in button is pinned to the bottom and the brand scrolls above it,
/// so the one thing to do here is on screen even on an iPhone SE at large
/// text sizes.
struct SignInView: View {

    let model: SignInModel
    /// Whether the backend offers email sign-in yet (#213, from app-config).
    var emailSignIn = false

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    /// Which button was used, so the spinner replaces that one and not both.
    @State private var provider = Provider.apple

    /// The email and password sheet, while open (#213).
    @State private var emailFlow: EmailSignInModel?

    private enum Provider { case apple, google }

    var body: some View {
        GeometryReader { proxy in
            ScrollView {
                VStack(spacing: 0) {
                    Image("WatchGuruLogo")
                        .resizable()
                        .scaledToFit()
                        // A decorative brand image: it does not grow with the
                        // text, and gives way to it on short screens.
                        .frame(maxWidth: 280, maxHeight: proxy.size.height * 0.3)
                        .accessibilityLabel("Watch Guru")

                    VStack(spacing: 10) {
                        Text("Always know which episode you're on.")
                            .font(.title.bold())
                            .foregroundStyle(.primary)
                            .accessibilityAddTraits(.isHeader)
                        Text("Track films and series, see where to stream them, and share what you watch with friends.")
                            .font(.body)
                            .foregroundStyle(Color.textSecondary)
                    }
                    // Whole, whatever the height: the page scrolls.
                    .fixedSize(horizontal: false, vertical: true)
                    .multilineTextAlignment(.center)
                    .padding(.top, 24)

                    highlights
                        .padding(.top, 24)

                    if dynamicTypeSize.isAccessibilitySize {
                        smallPrint
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.top, 24)
                    }
                }
                .padding(.horizontal, 28)
                .padding(.vertical, 24)
                .frame(maxWidth: 520)
                .frame(maxWidth: .infinity, minHeight: proxy.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        // Outside the reader, so its height is the visible area above the
        // sign-in block: the brand centres in it and stops scrolling once it
        // fits.
        .safeAreaInset(edge: .bottom, spacing: 0) {
            signInArea
                // Opaque, so text scrolled under it passes behind the button
                // rather than through it.
                .background { Color.screenBackground.ignoresSafeArea(edges: .bottom) }
        }
        .background { WelcomeBackground().ignoresSafeArea() }
        .sheet(item: $emailFlow) { flow in
            EmailSignInView(model: flow)
        }
        .environment(\.colorScheme, .dark)
        .onChange(of: model.state) { _, state in
            // Android announces this through a live region; VoiceOver needs
            // telling, or a failed sign-in sounds like nothing happened.
            if case .failed(let message) = state {
                AccessibilityNotification.Announcement(message).post()
            }
        }
    }

    /// The three things the app is for. Side by side, or stacked as rows once
    /// the text is too large for three columns.
    @ViewBuilder
    private var highlights: some View {
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 12) {
                Highlight(symbol: "play.circle.fill", label: "Up Next", stacked: true)
                Highlight(symbol: "play.tv.fill", label: "Where to watch", stacked: true)
                Highlight(symbol: "person.2.fill", label: "Friends", stacked: true)
            }
        } else {
            HStack(alignment: .top, spacing: 12) {
                Highlight(symbol: "play.circle.fill", label: "Up Next", stacked: false)
                Highlight(symbol: "play.tv.fill", label: "Where to watch", stacked: false)
                Highlight(symbol: "person.2.fill", label: "Friends", stacked: false)
            }
        }
    }

    private var signInArea: some View {
        VStack(spacing: 0) {
            SignInWithAppleButton(.signIn) { request in
                // .fullName because Apple returns the name only in this first
                // authorisation and never again; .email so the backend can link
                // an Apple account to a Google one for the same person.
                request.requestedScopes = [.fullName, .email]
                // Apple gets only the hash; the raw value goes to Watch Guru
                // with the token, which is what makes the token single-use.
                // The button calls this on the main thread, but its closure
                // type does not say so, hence assumeIsolated rather than a
                // Task: the nonce has to be on the request before it returns.
                request.nonce = MainActor.assumeIsolated {
                    provider = .apple
                    return model.beginSignIn().hashed
                }
            } onCompletion: { result in
                Task { await model.complete(result) }
            }
            // White on the dark welcome: Apple's guidelines allow the white
            // style on dark backgrounds, and black would vanish.
            .signInWithAppleButtonStyle(.white)
            .frame(height: 54)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .disabled(model.state == .signingIn)
            .accessibilityLabel("Sign in with Apple")
            .overlay {
                if model.state == .signingIn && provider == .apple {
                    signingIn
                }
            }

            // The same white, shape and height as Apple's, which its
            // guidelines ask of any other sign-in button beside it; and the
            // same as the Android app's Google button.
            Button {
                provider = .google
                Task { await model.signInWithGoogle() }
            } label: {
                Text("Sign in with Google")
                    .font(.system(size: 19, weight: .medium))
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .buttonStyle(.plain)
            .foregroundStyle(.black)
            .background(.white, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .frame(height: 54)
            .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .disabled(model.state == .signingIn)
            .overlay {
                if model.state == .signingIn && provider == .google {
                    signingIn
                }
            }
            .padding(.top, 12)

            // For people without Apple or Google, or who would rather not
            // use them (#213). Quieter than the two above: a text button.
            if emailSignIn {
                Button {
                    emailFlow = model.emailSignIn()
                } label: {
                    Text("Continue with email")
                        .font(.body.weight(.semibold))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.plain)
                .foregroundStyle(.white)
                .disabled(model.state == .signingIn)
                .padding(.top, 8)
            }

            #if DEBUG && targetEnvironment(simulator)
            // Sign in with Apple cannot work in the simulator (#206). Debug
            // builds talk to localhost, where tools/dev-backend.sh trusts a
            // mock issuer instead. Never in Release, never on a device.
            Button {
                Task { await model.signInAsTestUser() }
            } label: {
                Text(verbatim: "Sign in as test user (simulator)") // not copy
                    .font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.bordered)
            .tint(.white)
            .padding(.top, 10)
            .disabled(model.state == .signingIn)
            #endif

            if case .failed(let message) = model.state {
                Text(message)
                    .font(.footnote)
                    .foregroundStyle(Color.negative)
                    .multilineTextAlignment(.center)
                    .padding(.top, 10)
            }

            if !dynamicTypeSize.isAccessibilitySize { smallPrint }
        }
        .padding(.horizontal, 28)
        .padding(.top, 12)
        .padding(.bottom, 8)
        .frame(maxWidth: 520)
        .frame(maxWidth: .infinity)
    }

    /// Under the buttons. At the largest text sizes at the end of what
    /// scrolls instead: the sign-in block would not fit a small phone with it.
    private var smallPrint: some View {
        VStack(spacing: 0) {
            // Before there is an account, not only in Settings (#470).
            Link(destination: HelpSection.privacyPolicy) {
                Text("Privacy policy")
                    .font(.footnote)
                    .underline()
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }

            Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                .font(.caption2)
                .multilineTextAlignment(.center)
        }
        .foregroundStyle(Color.textSecondary)
    }

    /// Covers the button that was used while the session is being made.
    private var signingIn: some View {
        ProgressView()
            .tint(.black)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(.white, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}

extension EmailSignInModel: Identifiable {
    nonisolated var id: ObjectIdentifier { ObjectIdentifier(self) }
}

/// One of the three things the app is for, under the tagline.
private struct Highlight: View {
    let symbol: String
    let label: LocalizedStringKey
    let stacked: Bool

    var body: some View {
        Group {
            if stacked {
                HStack(spacing: 12) {
                    icon
                    text
                }
            } else {
                VStack(spacing: 8) {
                    icon
                    text.multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private var icon: some View {
        Image(systemName: symbol)
            .font(.title3)
            .foregroundStyle(Color.accentColor)
            .frame(width: 48, height: 48)
            .background(.quaternary, in: Circle())
            .accessibilityHidden(true)
    }

    private var text: some View {
        Text(label)
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.primary)
    }
}

/// The dark screen colour with a glow of the brand violet behind the logo.
/// Both are the dark values of the usual roles, because the welcome forces
/// the dark appearance.
private struct WelcomeBackground: View {
    var body: some View {
        ZStack {
            Color.screenBackground
            RadialGradient(
                colors: [Color.accentColor.opacity(0.28), Color.accentColor.opacity(0)],
                center: UnitPoint(x: 0.5, y: 0.22),
                startRadius: 0,
                endRadius: 360
            )
        }
    }
}
