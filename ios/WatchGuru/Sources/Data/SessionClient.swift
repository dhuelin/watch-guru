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
    /// the server takes the code only together with the password the
    /// sign-up was started with, so a code somebody else had mailed to the
    /// address finishes nothing.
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
    /// The presented token stops working the moment this succeeds, so the
    /// result must be stored before the next call goes out.
    func refresh(refreshToken: String) async throws(APIFailure) -> Tokens {
        try await run {
            try await AuthenticationAPI.refreshSession(
                refreshSession: RefreshSession(refreshToken: refreshToken),
                apiConfiguration: $0
            )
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
