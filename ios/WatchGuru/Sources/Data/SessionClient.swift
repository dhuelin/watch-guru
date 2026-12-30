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

    /// - Parameter requests: makes the requests in place of the generated
    ///   client's own code; for tests.
    init(baseURL: URL, requests: RequestBuilderFactory? = nil) {
        // Its own configuration, with no Authorization header ever set on it.
        let configuration = WatchGuruAPIAPIConfiguration(basePath: baseURL.absoluteString)
        if let requests { configuration.requestBuilderFactory = requests }
        self.configuration = configuration
    }

    /// Turns an Apple or Google identity token into a session.
    ///
    /// Also the account-creation call: the backend provisions a user the first
    /// time it sees a valid token from a trusted issuer.
    /// - Parameters:
    ///   - nonce: the raw nonce whose SHA-256 the token carries.
    ///   - authorizationCode: Apple's, from the same sign-in. The backend
    ///     needs it to end the sign-in at Apple should the account be deleted
    ///     (#419).
    /// - Returns: the session, and whether this sign-in created the account
    ///   (analytics counts a sign-up then, docs/ANALYTICS.md). A backend that
    ///   predates the flag reports no new account.
    func exchange(
        providerToken: String, nonce: String, authorizationCode: String? = nil
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        var newAccount = false
        let tokens = try await run {
            let response = try await AuthenticationAPI.createSession(
                exchangeToken: ExchangeToken(
                    authorizationCode: authorizationCode, nonce: nonce, providerToken: providerToken
                ),
                apiConfiguration: $0
            )
            newAccount = response.newAccount ?? false
            return response
        }
        return (tokens, newAccount)
    }

    // MARK: Email and password (#213)

    /// Starts signing up: the server mails a code, and nothing else happens
    /// until it comes back through ``verifyEmail(email:code:password:proof:)``.
    /// - Parameter proof: ties the code to this app; the server is shown
    ///   only its challenge here.
    func signUp(email: String, password: String, proof: DeviceProof) async throws(APIFailure) {
        try await call {
            try await AuthenticationAPI.signUpWithPassword(
                passwordSignUp: PasswordSignUp(challenge: proof.challenge, email: email, password: password),
                apiConfiguration: $0
            )
        }
    }

    /// Finishes signing up with the mailed code. The password and the proof
    /// go along: the server checks the code together with the password the
    /// sign-up was started with, and only for the app that asked for it.
    func verifyEmail(
        email: String, code: String, password: String, proof: DeviceProof
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        try await session {
            try await AuthenticationAPI.verifyEmail(
                verifyEmail: VerifyEmail(code: code, email: email, password: password, verifier: proof.verifier),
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
    /// - Parameter proof: ties the code to this app; the server is shown
    ///   only its challenge here.
    func requestPasswordReset(email: String, proof: DeviceProof) async throws(APIFailure) {
        try await call {
            try await AuthenticationAPI.requestPasswordReset(
                passwordResetRequest: PasswordResetRequest(challenge: proof.challenge, email: email),
                apiConfiguration: $0
            )
        }
    }

    /// Sets a new password with the mailed code; every other session ends.
    func resetPassword(
        email: String, code: String, password: String, proof: DeviceProof
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        try await session {
            try await AuthenticationAPI.resetPassword(
                passwordReset: PasswordReset(code: code, email: email, password: password, verifier: proof.verifier),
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
            throw Self.refusal(for: error)
        } catch let error as URLError {
            throw WatchGuruClient.failure(for: error)
        } catch {
            throw .unexpected(status: nil, message: error.localizedDescription)
        }
    }

    /// The failure, and how long to wait where the server says so.
    static func refusal(for error: ErrorResponse) -> APIFailure {
        let failure = WatchGuruClient.failure(for: error)
        guard case .unexpected(429, let code?) = failure,
              case .error(_, _, let response, _) = error,
              let header = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Retry-After"),
              let seconds = Int(header), seconds > 0
        else { return failure }
        return .paused(code: code, seconds: seconds)
    }

    /// How long a refresh may take. Well inside the server's grace window for
    /// a repeated refresh, so the repeat still lands in it.
    static let refreshTimeLimit: Duration = .seconds(15)

    /// How long after a refresh that got no answer it is repeated.
    static let repeatAfter: Duration = .milliseconds(1500)

    /// Rotates a refresh token.
    ///
    /// The presented token is spent the moment this succeeds, so the result
    /// must be stored before the next call goes out.
    ///
    /// A ``Renewal`` rather than a thrown ``APIFailure``, because the caller
    /// must tell two things apart that a failure blurs: the server refusing the
    /// token, which ends the session, and everything else, which does not
    /// (#406).
    ///
    /// A refresh that may have arrived without its answer coming back
    /// (``Renewal/unanswered``) is repeated once, soon. The server answers
    /// such a repeat only for a short while, so waiting for the user's next
    /// tap could be too late; that is also why the refresh has its own,
    /// shorter time limit.
    func refresh(refreshToken: String) async -> Renewal {
        let configuration = configuration
        return await SessionClient.renewal(repeatedAfter: SessionClient.repeatAfter) {
            let answer = await SessionClient.answer(within: SessionClient.refreshTimeLimit) {
                await SessionClient.refreshOnce(refreshToken: refreshToken, configuration: configuration)
            }
            // Nothing in time: the request may have arrived all the same.
            return answer ?? Renewal.unanswered
        }
    }

    private static func refreshOnce(
        refreshToken: String, configuration: WatchGuruAPIAPIConfiguration
    ) async -> Renewal {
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
        } catch {
            // The generated call throws `ErrorResponse` and nothing else; a
            // transport failure arrives wrapped in one.
            return SessionClient.renewal(for: error)
        }
    }

    /// One refresh, and one more if the first got no answer.
    ///
    /// - Parameter once: sends the refresh. Called a second time, after
    ///   `pause`, only when the first came to ``Renewal/unanswered``.
    static func renewal(
        repeatedAfter pause: Duration,
        once: @Sendable () async -> Renewal
    ) async -> Renewal {
        let first = await once()
        guard first == .unanswered else { return first }
        try? await Task.sleep(for: pause)
        return await once()
    }

    /// What `operation` came to, or nil if it took longer than `limit`; it is
    /// cancelled then.
    static func answer<T: Sendable>(
        within limit: Duration,
        of operation: @escaping @Sendable () async -> T
    ) async -> T? {
        await withTaskGroup(of: T?.self, returning: T?.self) { group in
            group.addTask { await operation() }
            group.addTask {
                try? await Task.sleep(for: limit)
                return nil
            }
            var first: T?
            if let finished = await group.next() { first = finished }
            // Whichever is still going: the request, or the clock.
            group.cancelAll()
            return first
        }
    }

    /// What a failed refresh says about the session.
    ///
    /// Refused means a 401 and nothing else. Any other status (a 5xx while the
    /// server restarts, a 429, a 403 or 404 from something in between) is an
    /// answer nobody expected, not the server judging the token.
    ///
    /// The refresh's own status goes no further unless it is a server error.
    /// A caller reads a 4xx as the server's answer to *its* request: the
    /// offline queue would drop a mark for good because the refresh, not the
    /// mark, was answered 429. It is never ``APIFailure/upstream`` either:
    /// that is about the catalogue, which a refresh does not touch.
    static func renewal(for error: ErrorResponse) -> Renewal {
        switch error {
        case .error(let status, _, _, let underlying):
            // A transport failure arrives wrapped, with a status that means
            // nothing.
            if let transport = underlying as? URLError {
                if mayHaveArrived(transport) { return .unanswered }
                return .unavailable(WatchGuruClient.failure(for: transport))
            }
            if status == 401 { return .refused }
            if status >= 500 { return .unavailable(.unexpected(status: status, message: nil)) }
            return .unavailable(.unexpected(status: nil, message: "session renewal answered \(status)")) // not copy
        }
    }

    /// Whether a request that failed in transport may have reached the server.
    /// Not when no connection was made at all: then there is nothing to repeat
    /// for, and the screen should show its offline state without a wait.
    static func mayHaveArrived(_ error: URLError) -> Bool {
        switch error.code {
        case .timedOut, .networkConnectionLost: true
        default: false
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
            throw Self.refusal(for: error)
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
    /// The request may have reached the server, but no answer came back: a
    /// timeout, a connection that dropped. The server may have rotated the
    /// token all the same, which is why this one is repeated soon (the server
    /// answers a repeat for a short while). The session stays.
    case unanswered
    /// No answer about the token: no connection, a server error, an answer
    /// that could not be read. The session stays, and the next call tries
    /// again.
    case unavailable(APIFailure)
}
