import AuthenticationServices
import SwiftUI

/// The screen shown when there is no usable token: the app's welcome.
///
/// Deliberately sparse. There is nothing to configure and no account to create
/// — the first valid token provisions one — so the only thing to do here is
/// sign in. What it does have is the brand: this is the first screen anyone
/// sees, so it leads with the logo, not a stock icon.
///
/// Always dark, whatever the appearance setting. The logo is drawn for a dark
/// ground (its "watch" is white), and a welcome that follows the phone's
/// light mode would put white letters on white.
struct SignInView: View {

    let model: SignInModel

    @ScaledMetric(relativeTo: .largeTitle) private var logoWidth: CGFloat = 260

    var body: some View {
        GeometryReader { proxy in
            ScrollView {
                VStack(spacing: 0) {
                    Spacer(minLength: 24)

                    Image("WatchGuruLogo")
                        .resizable()
                        .scaledToFit()
                        .frame(maxWidth: min(logoWidth, 320))
                        .accessibilityLabel("Watch Guru")

                    VStack(spacing: 10) {
                        Text("Always know which episode you're on.")
                            .font(.title.bold())
                            .foregroundStyle(.white)
                        Text("Track films and series, see where to stream them, and share what you watch with friends.")
                            .font(.body)
                            .foregroundStyle(.white.opacity(0.72))
                    }
                    .multilineTextAlignment(.center)
                    .padding(.top, 28)

                    HStack(alignment: .top, spacing: 12) {
                        Highlight(symbol: "checkmark.circle.fill", label: "Up Next")
                        Highlight(symbol: "play.tv.fill", label: "Where to watch")
                        Highlight(symbol: "person.2.fill", label: "Friends")
                    }
                    .padding(.top, 28)

                    Spacer(minLength: 32)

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
                        request.nonce = MainActor.assumeIsolated { model.beginSignIn().hashed }
                    } onCompletion: { result in
                        Task { await model.complete(result) }
                    }
                    // White on the dark welcome: Apple's guidelines allow the
                    // white style on dark backgrounds, and black would vanish.
                    .signInWithAppleButtonStyle(.white)
                    .frame(height: 54)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .disabled(model.state == .signingIn)
                    .accessibilityLabel("Sign in with Apple")

                    if case .failed(let message) = model.state {
                        Text(message)
                            .font(.footnote)
                            .foregroundStyle(.red)
                            .multilineTextAlignment(.center)
                            .padding(.top, 12)
                    }

                    Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                        .font(.caption2)
                        .foregroundStyle(.white.opacity(0.55))
                        .multilineTextAlignment(.center)
                        .padding(.top, 20)
                }
                .padding(.horizontal, 28)
                .padding(.vertical, 16)
                .frame(maxWidth: 520)
                .frame(maxWidth: .infinity, minHeight: proxy.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .background { WelcomeBackground().ignoresSafeArea() }
        .environment(\.colorScheme, .dark)
    }
}

/// One of the three things the app is for, under the tagline.
private struct Highlight: View {
    let symbol: String
    let label: LocalizedStringKey

    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: symbol)
                .font(.title3)
                .foregroundStyle(Color.accentColor)
                .frame(width: 48, height: 48)
                .background(.white.opacity(0.08), in: Circle())
                .accessibilityHidden(true)
            Text(label)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.white.opacity(0.85))
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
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
                colors: [Color.accentColor.opacity(0.28), .clear],
                center: UnitPoint(x: 0.5, y: 0.22),
                startRadius: 0,
                endRadius: 360
            )
        }
    }
}
