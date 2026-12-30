import Accessibility
import AuthenticationServices
import Foundation
import GoogleSignIn
import Observation
import UIKit
import WatchGuruAPI
import WidgetKit

/// Where the app stands with respect to having a usable token.
enum AuthState: Equatable {
    /// Deciding, on launch, whether a stored token exists.
    case checking
    case signedOut
    case signingIn
    case signedIn
    case failed(String)
}

/// Sign in with Apple or Google, and sign out.
///
/// The backend accepts the provider's identity token directly as a bearer token
/// — there is no exchange step and no registration call. An account comes into
/// existence the first time a valid token arrives.
///
/// The model does not run the authorisation itself: `SignInWithAppleButton`
/// already presents its own `ASAuthorizationController`, so driving a second
/// one here would prompt the user twice. It takes the button's result instead.
///
/// Apple's identity token is exchanged for a session this app can renew
/// silently (#26); it is never stored. The renewal itself is not here — it
/// happens inside ``WatchGuruClient``, on the server's 401, so every call
/// benefits rather than only the ones a screen remembered to guard.
@Observable
@MainActor
final class SignInModel {

    private(set) var state: AuthState = .checking

    /// A failure that must not change the auth state — a delete that fails
    /// leaves the user signed in, so it cannot travel as `.failed`.
    var accountError: String?

    /// While the server deletes the account, which takes seconds when Apple
    /// or Trakt has to be told first (#548).
    private(set) var isDeletingAccount = false

    /// Cleared local data belongs to whoever was signed in. Set by ``Session``.
    ///
    /// Not observed: a callback is wiring, not state, and nothing renders it.
    @ObservationIgnored
    var onSignedOut: (@Sendable () -> Void)?

    /// Run while the session is still usable, before the token is cleared.
    ///
    /// For the one piece of sign-out that is an authenticated request rather
    /// than a local wipe: telling the backend to forget this device, which
    /// cannot be done once the token has gone.
    var onSigningOut: (@Sendable () async -> Void)?

    /// Run with the new session before it is saved, so before any request can
    /// be made with it: what another account left on this phone goes here.
    @ObservationIgnored
    var onStarting: (@MainActor (Tokens) async -> Void)?

    /// Run once a session exists, for work that needs one.
    var onSignedIn: (@Sendable () async -> Void)?

    private let tokens: TokenStore
    private let client: WatchGuruClient
    private let sessions: SessionClient

    /// The nonce of the sign-in in progress, from the moment Apple's sheet is
    /// asked for until its result arrives. Not observed: nothing renders it.
    @ObservationIgnored
    private var pendingNonce: SignInNonce?

    /// The end of the last session, which still needs its token for a moment.
    /// A new one is saved only after it, or it would be cleared with the old.
    @ObservationIgnored
    private var ending: Task<Void, Never>?

    init(tokens: TokenStore, client: WatchGuruClient, sessions: SessionClient) {
        self.tokens = tokens
        self.client = client
        self.sessions = sessions
        state = tokens.tokens() == nil ? .signedOut : .signedIn
    }

    /// Starts a sign-in: a fresh nonce, whose hash goes into Apple's request.
    func beginSignIn() -> SignInNonce {
        let nonce = SignInNonce.make()
        pendingNonce = nonce
        return nonce
    }

    /// Handles the result handed back by `SignInWithAppleButton`.
    func complete(_ result: Result<ASAuthorization, Error>) async {
        let nonce = pendingNonce
        pendingNonce = nil
        switch result {
        case .success(let authorization):
            guard let nonce else {
                state = .failed(String(localized: "That sign-in could not be completed. Please try again."))
                return
            }
            await store(authorization, nonce: nonce)

        case .failure(let error as ASAuthorizationError) where error.code == .canceled:
            // Backing out of the sheet is not a failure worth showing.
            state = .signedOut

        case .failure(let error):
            state = .failed(error.localizedDescription)
        }
    }

    private func store(_ authorization: ASAuthorization, nonce: SignInNonce) async {
        guard
            let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
            let data = credential.identityToken,
            let token = String(data: data, encoding: .utf8)
        else {
            state = .failed(String(localized: "Apple did not return an identity token."))
            return
        }

        guard let newAccount = await startSession(
            providerToken: token,
            nonce: nonce,
            // Good for five minutes and one use, and only with a key the
            // backend holds. Missing, the sign-in goes on without it.
            authorizationCode: credential.authorizationCode.flatMap { String(data: $0, encoding: .utf8) },
            // Apple accepted the user, we did not. Almost always a
            // configuration mismatch — the bundle id is not in the backend's
            // audience list — so the message says the session failed rather
            // than blaming the sign-in.
            failure: String(localized: "Signed in with Apple, but Watch Guru couldn't start a session. Please try again.")
        ) else { return }

        // Apple returns the user's name ONLY in this first authorisation
        // response, and never in the token or on any later sign-in. If it is
        // not captured and sent now, the account keeps its placeholder display
        // name permanently — there is no way to ask Apple again.
        //
        // A failure here is deliberately not fatal: a wrong display name is a
        // far smaller problem than refusing a sign-in that otherwise worked.
        if let name = credential.fullName, let formatted = Self.format(name) {
            _ = try? await client.updateProfile(UpdateProfile(displayName: formatted))
        }

        UsageAnalytics.signedIn(method: .apple, newAccount: newAccount)
        state = .signedIn
        await onSignedIn?()
    }

    /// Sign in with Google (#208): Google's own sheet, then the same exchange
    /// as Apple's.
    ///
    /// Unlike Apple's, Google's button is ours, so the model runs the flow
    /// itself. The token's audience is the iOS OAuth client (`GIDClientID` in
    /// the Info.plist), which is why that id is in the backend's audience
    /// list alongside the Android app's web client.
    func signInWithGoogle() async {
        guard let presenter = Self.topViewController() else {
            state = .failed(String(localized: "That sign-in could not be completed. Please try again."))
            return
        }
        let nonce = beginSignIn()
        defer { pendingNonce = nil }
        state = .signingIn

        let token: String
        do {
            token = try await Self.googleIDToken(presenting: presenter, nonce: nonce.hashed)
        } catch let error as GIDSignInError where error.code == .canceled {
            // Backing out of Google's page, as with Apple's sheet.
            state = .signedOut
            return
        } catch {
            state = .failed(String(localized: "Couldn't sign in with Google. Please try again."))
            return
        }

        guard let newAccount = await startSession(
            providerToken: token,
            nonce: nonce,
            failure: String(localized: "Signed in with Google, but Watch Guru couldn't start a session. Please try again.")
        ) else { return }

        UsageAnalytics.signedIn(method: .google, newAccount: newAccount)
        state = .signedIn
        await onSignedIn?()
    }

    /// The email and password flow (#213), for the sheet that runs it. It
    /// talks to the same session endpoints and ends in ``completeEmailSignIn``.
    func emailSignIn() -> EmailSignInModel {
        EmailSignInModel(sessions: sessions) { [weak self] tokens, newAccount in
            await self?.completeEmailSignIn(tokens, newAccount: newAccount)
        }
    }

    private func completeEmailSignIn(_ session: Tokens, newAccount: Bool) async {
        await begin(session)
        UsageAnalytics.signedIn(method: .email, newAccount: newAccount)
        state = .signedIn
        await onSignedIn?()
    }

    #if DEBUG && targetEnvironment(simulator)
    /// The exchange half of ``DevSignIn``: same endpoint, same nonce rules as
    /// an Apple token, but no name to capture and no analytics.
    func completeDevSignIn(providerToken: String, nonce: SignInNonce) async {
        pendingNonce = nil
        state = .signingIn
        do {
            let session = try await sessions.exchange(providerToken: providerToken, nonce: nonce.raw)
            await begin(session.tokens)
        } catch {
            state = .failed("The local backend refused the test sign-in. Is tools/dev-backend.sh running? (\(error.localizedDescription))") // not copy
            return
        }
        state = .signedIn
        await onSignedIn?()
    }

    func failDevSignIn(_ message: String) {
        pendingNonce = nil
        state = .failed(message)
    }
    #endif

    /// Trades a provider's ID token for one of ours. The provider's lasts
    /// about an hour and cannot be renewed without putting its sheet in front
    /// of the user again; what this stores refreshes silently for thirty days.
    ///
    /// - Returns: nil if no session exists, and the state already carries
    ///   `failure`; else whether this sign-in created the account.
    private func startSession(
        providerToken: String, nonce: SignInNonce, authorizationCode: String? = nil, failure: String
    ) async -> Bool? {
        state = .signingIn
        do {
            let session = try await sessions.exchange(
                providerToken: providerToken, nonce: nonce.raw, authorizationCode: authorizationCode
            )
            await begin(session.tokens)
            return session.newAccount
        } catch {
            state = .failed(failure)
            UsageAnalytics.logOnceConsented(.errorShown(.signIn))
            return nil
        }
    }

    /// Every sign-in ends here: the last session is over, the phone holds
    /// nothing of another account, and only then is there a new session.
    private func begin(_ session: Tokens) async {
        await ending?.value
        await onStarting?(session)
        tokens.save(session)
    }

    /// Google's sheet, reduced to the one string this app needs.
    ///
    /// Through the completion handler rather than the SDK's async overload,
    /// so that only the token, a String, crosses back: the result object is
    /// not Sendable.
    private static func googleIDToken(presenting presenter: UIViewController, nonce: String) async throws -> String {
        try await withCheckedThrowingContinuation { continuation in
            // The hash goes into the ID token's nonce claim, exactly as it
            // does for Apple; the backend checks it against the raw value.
            GIDSignIn.sharedInstance.signIn(
                withPresenting: presenter,
                hint: nil,
                additionalScopes: nil,
                nonce: nonce
            ) { result, error in
                if let token = result?.user.idToken?.tokenString {
                    continuation.resume(returning: token)
                } else {
                    continuation.resume(throwing: error ?? GIDSignInError(.unknown))
                }
            }
        }
    }

    /// What Google's sheet is presented from: the key window's top-most
    /// controller, since SwiftUI gives a view no controller of its own.
    private static func topViewController() -> UIViewController? {
        let window = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)
        var top = window?.rootViewController
        while let presented = top?.presentedViewController {
            top = presented
        }
        return top
    }

    /// Clears the token, and everything derived from it.
    ///
    /// A shared device must not leak the previous user's watch history, so this
    /// is not only about the token.
    func signOut() {
        let refreshToken = tokens.tokens()?.refreshToken
        // The screen changes now and the local data goes now; the token itself
        // survives a moment longer, because the hook below is a request that
        // needs the session it is ending. Nothing on the sign-in screen makes a
        // request, so the user waits for nothing.
        URLCache.shared.removeAllCachedResponses()
        ImageLoader.shared.clear()
        // Google keeps its own record of the signed-in user in the Keychain;
        // without this the next person to tap the button would be offered
        // the previous one's account first. A no-op after an Apple sign-in.
        GIDSignIn.sharedInstance.signOut()
        UsageAnalytics.signedOut()
        onSignedOut?()
        state = .signedOut

        ending = Task { [tokens, sessions, onSigningOut] in
            // Bounded by the hook itself, so a dead network cannot leave a
            // usable token in the Keychain of a phone just handed over.
            await onSigningOut?()
            tokens.clear()
            // Drawn before this, when the kept data went, the widgets found a
            // session with nothing in it; now they ask to sign in (#481).
            WidgetCenter.shared.reloadAllTimelines()

            // Revoking server-side is best-effort and deliberately last: a
            // user who taps sign out on a plane must still be signed out. The
            // refresh token expires on its own if this never reaches us.
            // On its own: the next sign-in does not wait for it.
            if let refreshToken {
                Task { await sessions.logout(refreshToken: refreshToken) }
            }
        }
    }

    /// Deletes the account server-side, then signs out.
    ///
    /// Required by App Review for any app offering account creation, and the
    /// backend cascades the delete rather than setting a flag.
    func deleteAccount() async {
        guard !isDeletingAccount else { return }
        isDeletingAccount = true
        defer { isDeletingAccount = false }
        var spoken = AttributedString(String(localized: "Deleting your account…"))
        // VoiceOver is still reading the button that was pressed.
        spoken.accessibilitySpeechAnnouncementPriority = .high
        AccessibilityNotification.Announcement(spoken).post()
        let account = tokens.tokens()?.accountId
        do {
            try await client.deleteAccount()
            // The session can end on its own meanwhile, and somebody else
            // sign in: theirs stays.
            if let now = tokens.tokens(), now.accountId != account { return }
            signOut()
        } catch {
            // Not for the next session: whoever is signed out reads that.
            guard state == .signedIn, tokens.tokens()?.accountId == account else { return }
            accountError = error.message
        }
    }

    /// The session ended for a reason the user cannot retry away.
    ///
    /// Called from ``WatchGuruClient`` when a renewal is refused: the refresh
    /// token was revoked, expired, or the server detected it being reused. The
    /// tokens are already cleared by then; this is what moves the UI.
    func sessionExpired() {
        guard state == .signedIn else { return }
        // As on sign-out: the next person to sign in is not counted as this one.
        UsageAnalytics.signedOut()
        state = .failed(String(localized: "Your session expired. Please sign in again."))
    }

    private static func format(_ name: PersonNameComponents) -> String? {
        let formatted = PersonNameComponentsFormatter.localizedString(from: name, style: .default)
        return formatted.isEmpty ? nil : formatted
    }
}
