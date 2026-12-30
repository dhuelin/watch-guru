import Foundation
import Observation

/// Sign up, sign in and reset a password with an email address (#213).
///
/// Every route ends with a session from the server, handed to `finish`; a
/// new account or a new password exists only once the six-digit code the
/// server mailed comes back (docs/AUTHENTICATION.md).
///
/// A code is good only in the flow that asked for it: the model's
/// ``DeviceProof`` goes along with every request for a code and with every
/// code. It lives as long as the model does, so a code asked for again here
/// works, and one from an earlier flow, or from somebody else, does not.
@Observable
@MainActor
final class EmailSignInModel {

    enum Step: Equatable {
        case signIn
        case signUp
        /// Enter the code mailed after signing up.
        case verify
        /// Ask for a code to set a new password.
        case forgot
        /// Enter that code and the new password.
        case reset
    }

    private(set) var step = Step.signIn
    // Editing a field clears the last refusal, which was about the old text.
    var email = "" { didSet { error = nil } }
    var password = "" { didSet { error = nil } }
    var code = "" { didSet { error = nil } }
    private(set) var busy = false
    private(set) var error: String?
    /// A quiet confirmation, such as a code sent again.
    private(set) var notice: String?
    /// How many codes were asked for in this flow.
    private(set) var codesAsked = 0
    /// Seconds until another code can be asked for.
    private(set) var resendIn = 0

    /// The shortest password the server takes; it checks again.
    static let minimumLength = 8

    @ObservationIgnored private let sessions: any EmailSessions
    @ObservationIgnored private let proof: DeviceProof
    @ObservationIgnored private let resendPause: Int
    @ObservationIgnored private var countdown: Task<Void, Never>?
    /// When the last code was asked for; nil once its tries are spent.
    @ObservationIgnored private var codeSentAt: ContinuousClock.Instant?
    /// Wrong codes since then. Each counts against every code of this flow
    /// that is still open.
    @ObservationIgnored private var wrongCodes = 0
    /// The wrong tries a code takes (docs/AUTHENTICATION.md).
    private static let codeTries = 3
    /// How long the server takes a code (docs/AUTHENTICATION.md).
    private static let codeLifetime = Duration.seconds(15 * 60)
    @ObservationIgnored private let finish: @MainActor (Tokens, Bool) async -> Void

    /// - Parameter resendPause: seconds before another code can be asked for;
    ///   an address is sent only a few.
    init(
        sessions: any EmailSessions,
        proof: DeviceProof = .make(),
        resendPause: Int = 30,
        finish: @escaping @MainActor (Tokens, Bool) async -> Void
    ) {
        self.sessions = sessions
        self.proof = proof
        self.resendPause = resendPause
        self.finish = finish
    }

    var trimmedEmail: String {
        email.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Whether the main button can do anything yet.
    var canSubmit: Bool {
        guard !busy, trimmedEmail.contains("@") else { return false }
        switch step {
        case .signIn: return !password.isEmpty
        case .signUp: return password.count >= Self.minimumLength
        case .verify: return code.filter(\.isNumber).count == 6
        case .forgot: return true
        case .reset: return code.filter(\.isNumber).count == 6 && password.count >= Self.minimumLength
        }
    }

    /// Whether asking for another code can do anything.
    var canResend: Bool { !busy && resendIn == 0 }

    /// Whether a code is on its way, good only as long as this flow is open.
    var awaitsCode: Bool { step == .verify || step == .reset }

    /// Whether the last digit has just been typed or filled in, and nothing
    /// else is asked for: the code is then sent without a tap.
    func isComplete(after old: String) -> Bool {
        step == .verify && old.filter(\.isNumber).count < 6 && canSubmit
    }

    func show(_ next: Step) {
        error = nil
        notice = nil
        if next == .signUp || next == .forgot { password = "" }
        step = next
    }

    func submit() async {
        guard canSubmit else { return }
        busy = true
        error = nil
        notice = nil
        defer { busy = false }
        let email = trimmedEmail
        let code = code.filter(\.isNumber)
        do {
            switch step {
            case .signIn:
                let session = try await sessions.signIn(email: email, password: password)
                await finish(session.tokens, session.newAccount)
            case .signUp:
                try await sessions.signUp(email: email, password: password, proof: proof)
                self.code = ""
                step = .verify
                codeSent()
            case .verify:
                let session = try await sessions.verifyEmail(
                    email: email, code: code, password: password, proof: proof)
                await finish(session.tokens, session.newAccount)
            case .forgot:
                try await sessions.requestPasswordReset(email: email, proof: proof)
                self.code = ""
                password = ""
                step = .reset
                codeSent()
            case .reset:
                let session = try await sessions.resetPassword(
                    email: email, code: code, password: password, proof: proof)
                await finish(session.tokens, session.newAccount)
            }
        } catch {
            refused(error)
        }
    }

    /// Shows a refusal in the app's words.
    func refused(_ failure: APIFailure) {
        let codeWorks = codeSentAt.map { ContinuousClock.now - $0 < Self.codeLifetime } ?? false
        error = Self.message(for: failure, step: step, codesAsked: codesAsked, codeWorks: codeWorks)
        if awaitsCode, case .unexpected(_, "invalid_code") = failure {
            wrongCodes += 1
            // The server says so only at the try after the last one.
            if wrongCodes >= Self.codeTries { codeSentAt = nil }
        }
        if awaitsCode, case .unexpected(_, "too_many_attempts") = failure {
            // Told to ask for a new code: then it must be possible.
            countdown?.cancel()
            resendIn = 0
            codeSentAt = nil
        }
    }

    /// One more code is on its way.
    private func codeSent() {
        codesAsked += 1
        resendIn = resendPause
        countdown?.cancel()
        // Counted from the clock: ticks stop while the person reads the mail.
        let sent = ContinuousClock.now
        codeSentAt = sent
        wrongCodes = 0
        let pause = resendPause
        countdown = Task { [weak self] in
            var left = pause
            while left > 0 {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled else { return }
                left = max(0, pause - Int((ContinuousClock.now - sent).components.seconds))
                self?.resendIn = left
            }
        }
    }

    /// Mails the code again: for signing up with the password still in hand,
    /// or for a reset.
    func resendCode() async {
        guard canResend else { return }
        busy = true
        error = nil
        notice = nil
        defer { busy = false }
        do {
            if step == .verify {
                try await sessions.signUp(email: trimmedEmail, password: password, proof: proof)
            } else {
                try await sessions.requestPasswordReset(email: trimmedEmail, proof: proof)
            }
            // The old code's digits are in the way of the new one.
            code = ""
            notice = String(localized: "We sent a new code.")
            codeSent()
        } catch {
            refused(error)
        }
    }

    /// The server's reason in the app's words; the codes are in
    /// docs/AUTHENTICATION.md.
    nonisolated static func message(
        for failure: APIFailure, step: Step = .verify, codesAsked: Int = 1, codeWorks: Bool? = nil
    ) -> String {
        // Whether a code sent earlier can still be good.
        let codeWorks = codeWorks ?? (step == .verify || step == .reset)
        switch failure {
        case .paused("too_many_codes", let seconds):
            return tooManyCodes(wait(seconds), codeWorks: codeWorks)
        case .paused("too_many_attempts", let seconds) where step == .signIn:
            return switch wait(seconds) {
            case .minutes(let minutes):
                String(localized: "Too many tries. Try again in about \(minutes) minutes, or reset your password.")
            case .hours(let hours):
                String(localized: "Too many tries. Try again in about \(hours) hours, or reset your password.")
            }
        case .paused(let code, _):
            return message(for: .unexpected(status: 429, message: code), step: step, codesAsked: codesAsked, codeWorks: codeWorks)
        case .offline:
            return failure.message
        case .unexpected(_, let code?):
            switch code {
            case "invalid_email":
                return String(localized: "That doesn't look like an email address.")
            case "weak_password":
                return String(localized: "Use a password of 8 to 64 characters.")
            case "invalid_code":
                let wrong = String(localized: "That code isn't right or has expired.")
                return codesAsked > 1 ? wrong + " " + String(localized: "Use the code from the newest email.") : wrong
            case "invalid_credentials":
                return String(localized: "That email and password don't match.")
            case "too_many_attempts":
                // Wrong passwords pause signing in; wrong codes spend the code.
                return step == .signIn
                    ? String(localized: "Too many tries. Try again later, or reset your password.")
                    : String(localized: "Too many wrong codes. Ask for a new one.")
            case "too_many_codes":
                return tooManyCodes(nil, codeWorks: codeWorks)
            case "account_conflict":
                return String(localized: "This email already has an account. Sign in with Apple or Google, the way you first did.")
            default:
                break
            }
        default:
            break
        }
        return String(localized: "Couldn't sign in. Please try again.")
    }

    /// The address has been sent its share of codes for now. A code already
    /// here may still work.
    private nonisolated static func tooManyCodes(_ wait: Wait?, codeWorks: Bool) -> String {
        let refusal = switch wait {
        case .minutes(let minutes):
            String(localized: "Too many codes were sent to this address. Try again in about \(minutes) minutes.")
        case .hours(let hours):
            String(localized: "Too many codes were sent to this address. Try again in about \(hours) hours.")
        case nil:
            String(localized: "Too many codes were sent to this address. Try again later.")
        }
        guard codeWorks else { return refusal }
        return refusal + " " + String(localized: "A code you already received still works.")
    }

    enum Wait: Equatable {
        case minutes(Int)
        case hours(Int)
    }

    /// Rounded up, so that nobody is sent back too early: to a minute, five
    /// minutes or an hour.
    nonisolated static func wait(_ seconds: Int) -> Wait {
        let minutes = (seconds + 59) / 60
        if minutes <= 5 { return .minutes(minutes) }
        if minutes <= 55 { return .minutes((minutes + 4) / 5 * 5) }
        return .hours((minutes + 59) / 60)
    }
}

/// The email and password calls as the flow needs them: ``SessionClient`` in
/// the app, a stand-in in tests.
protocol EmailSessions: Sendable {
    func signUp(email: String, password: String, proof: DeviceProof) async throws(APIFailure)
    func verifyEmail(
        email: String, code: String, password: String, proof: DeviceProof
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool)
    func signIn(email: String, password: String) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool)
    func requestPasswordReset(email: String, proof: DeviceProof) async throws(APIFailure)
    func resetPassword(
        email: String, code: String, password: String, proof: DeviceProof
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool)
}

extension SessionClient: EmailSessions {}
