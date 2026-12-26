import Foundation
import WatchGuruAPI

/// The token endpoints: exchanging a provider sign-in for a session, renewing
/// one, and ending one.
///
/// Separate from ``WatchGuruClient`` for two reasons. It is the only part of
/// the app that talks to the API without a session, and it must never carry the
/// retry-on-401 behaviour — a refusal from the refresh endpoint would otherwise
/// trigger a refresh, which fails, which triggers a refresh.
actor SessionClient {

    private let configuration: WatchGuruAPIAPIConfiguration

    init(baseURL: URL) {
        // Its own configuration, with no Authorization header ever set on it.
        self.configuration = WatchGuruAPIAPIConfiguration(basePath: baseURL.absoluteString)
    }

    /// Turns an Apple or Google identity token into a session.
    ///
    /// Also the account-creation call: the backend provisions a user the first
    /// time it sees a valid token from a trusted issuer.
    /// - Parameter nonce: the raw nonce whose SHA-256 the token carries.
    /// - Returns: the session, and whether this sign-in created the account
    ///   (analytics counts a sign-up then, docs/ANALYTICS.md). A backend that
    ///   predates the flag reports no new account.
    func exchange(providerToken: String, nonce: String) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        var newAccount = false
        let tokens = try await run {
            let response = try await AuthenticationAPI.createSession(
                exchangeToken: ExchangeToken(nonce: nonce, providerToken: providerToken),
                apiConfiguration: $0
            )
            newAccount = response.newAccount ?? false
            return response
        }
        return (tokens, newAccount)
    }

    // MARK: Email and password (#213)

    /// Starts signing up: the server mails a code, and nothing else happens
    /// until it comes back through ``verifyEmail(email:code:password:)``.
    func signUp(email: String, password: String) async throws(APIFailure) {
        try await call {
            try await AuthenticationAPI.signUpWithPassword(
                passwordCredentials: PasswordCredentials(email: email, password: password),
                apiConfiguration: $0
            )
        }
    }

    /// Finishes signing up with the mailed code. The password goes along:
    /// the server checks the code together with the password the sign-up
    /// was started with.
    func verifyEmail(
        email: String, code: String, password: String
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        try await session {
            try await AuthenticationAPI.verifyEmail(
                verifyEmail: VerifyEmail(code: code, email: email, password: password),
                apiConfiguration: $0
            )
        }
    }

    func signIn(email: String, password: String) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        try await session {
            try await AuthenticationAPI.signInWithPassword(
                passwordCredentials: PasswordCredentials(email: email, password: password),
                apiConfiguration: $0
            )
        }
    }

    /// Mails a code to set a new password, if the address has an account. The
    /// answer is the same either way.
    func requestPasswordReset(email: String) async throws(APIFailure) {
        try await call {
            try await AuthenticationAPI.requestPasswordReset(
                passwordResetRequest: PasswordResetRequest(email: email),
                apiConfiguration: $0
            )
        }
    }

    /// Sets a new password with the mailed code; every other session ends.
    func resetPassword(email: String, code: String, password: String) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        try await session {
            try await AuthenticationAPI.resetPassword(
                passwordReset: PasswordReset(code: code, email: email, password: password),
                apiConfiguration: $0
            )
        }
    }

    private func session(
        _ operation: (WatchGuruAPIAPIConfiguration) async throws -> SessionResponse
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        var newAccount = false
        let tokens = try await run {
            let response = try await operation($0)
            newAccount = response.newAccount ?? false
            return response
        }
        return (tokens, newAccount)
    }

    private func call(
        _ operation: (WatchGuruAPIAPIConfiguration) async throws -> Void
    ) async throws(APIFailure) {
        do {
            try await operation(configuration)
        } catch let error as ErrorResponse {
            throw WatchGuruClient.failure(for: error)
        } catch let error as URLError {
            throw WatchGuruClient.failure(for: error)
        } catch {
            throw .unexpected(status: nil, message: error.localizedDescription)
        }
    }

    /// Rotates a refresh token.
    ///
    /// The presented token is spent the moment this succeeds, so the result
    /// must be stored before the next call goes out.
    ///
    /// A ``Renewal`` rather than a thrown ``APIFailure``, because the caller
    /// must tell two things apart that a failure blurs: the server refusing the
    /// token, which ends the session, and everything else, which does not
    /// (#406).
    func refresh(refreshToken: String) async -> Renewal {
        do {
            let response = try await AuthenticationAPI.refreshSession(
                refreshSession: RefreshSession(refreshToken: refreshToken),
                apiConfiguration: configuration
            )
            // expiresIn is converted here, against the moment the response
            // arrived; see `run`.
            return .renewed(Tokens(
                accessToken: response.accessToken,
                refreshToken: response.refreshToken,
                expiresIn: response.expiresIn
            ))
        } catch let error as ErrorResponse {
            return SessionClient.renewal(for: error)
        } catch let error as URLError {
            return .unavailable(WatchGuruClient.failure(for: error))
        } catch {
            return .unavailable(.unexpected(status: nil, message: error.localizedDescription))
        }
    }

    /// What a failed refresh says about the session.
    ///
    /// Refused means a 401 and nothing else. Any other status (a 5xx while the
    /// server restarts, a 429, a 403 or 404 from something in between) is an
    /// answer nobody expected, not the server judging the token. It is never
    /// ``APIFailure/upstream`` either: that is about the catalogue, which a
    /// refresh does not touch.
    static func renewal(for error: ErrorResponse) -> Renewal {
        switch error {
        case .error(let status, _, _, let underlying):
            // A transport failure arrives wrapped, with a status that means
            // nothing.
            if let transport = underlying as? URLError {
                return .unavailable(WatchGuruClient.failure(for: transport))
            }
            if status == 401 { return .refused }
            return .unavailable(.unexpected(status: status, message: nil))
        }
    }

    /// The app versions the backend still serves (#327); nil when it can't be
    /// read, which never blocks the app.
    func appConfig() async -> AppConfigResponse? {
        try? await AppConfigControllerAPI.getAppConfig(apiConfiguration: configuration)
    }

    /// Ends the session server-side.
    ///
    /// Best-effort by design, and it does not throw: the local tokens are
    /// cleared whether or not this succeeds, because a user who taps sign out
    /// on a plane must still be signed out. The server-side token then expires
    /// on its own.
    func logout(refreshToken: String) async {
        _ = try? await AuthenticationAPI.endSession(
            refreshSession: RefreshSession(refreshToken: refreshToken),
            apiConfiguration: configuration
        )
    }

    private func run(
        _ operation: (WatchGuruAPIAPIConfiguration) async throws -> SessionResponse
    ) async throws(APIFailure) -> Tokens {
        do {
            let response = try await operation(configuration)
            // expiresIn is converted here, against the moment the response
            // arrived, rather than trusting refreshTokenExpiresAt against a
            // device clock that may be wrong.
            return Tokens(
                accessToken: response.accessToken,
                refreshToken: response.refreshToken,
                expiresIn: response.expiresIn
            )
        } catch let error as ErrorResponse {
            throw WatchGuruClient.failure(for: error)
        } catch let error as URLError {
            throw WatchGuruClient.failure(for: error)
        } catch {
            throw .unexpected(status: nil, message: error.localizedDescription)
        }
    }
}

/// What a renewal of the session came to.
enum Renewal: Equatable, Sendable {
    case renewed(Tokens)
    /// The server said no to the refresh token itself (a 401): revoked,
    /// expired, or presented twice. The user has to sign in again.
    case refused
    /// No answer about the token: no connection, a server error, an answer
    /// that could not be read. The session stays, and the next call tries
    /// again.
    case unavailable(APIFailure)
}
