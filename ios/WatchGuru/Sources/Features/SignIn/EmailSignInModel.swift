import Foundation
import Observation

/// Sign up, sign in and reset a password with an email address (#213).
///
/// Every route ends with a session from the server, handed to `finish`; a
/// new account or a new password exists only once the six-digit code the
/// server mailed comes back (docs/AUTHENTICATION.md).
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
    // Not while codes are refused: that reason is why the buttons rest.
    var email = "" { didSet { if !codesRefused { error = nil } } }
    var password = "" { didSet { if !codesRefused { error = nil } } }
    var code = "" { didSet { if !codesRefused { error = nil } } }
    private(set) var busy = false
    private(set) var error: String?
    /// The server takes no more codes for this address for now, so neither
    /// this code nor a new one can work: both buttons rest.
    private(set) var codesRefused = false
    /// A quiet confirmation, such as a code sent again.
    private(set) var notice: String?

    /// The shortest password the server takes; it checks again.
    static let minimumLength = 8

    @ObservationIgnored private let sessions: SessionClient
    @ObservationIgnored private let finish: @MainActor (Tokens, Bool) async -> Void

    init(sessions: SessionClient, finish: @escaping @MainActor (Tokens, Bool) async -> Void) {
        self.sessions = sessions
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
        case .verify: return code.filter(\.isNumber).count == 6 && !codesRefused
        case .forgot: return true
        case .reset:
            return code.filter(\.isNumber).count == 6 && !codesRefused && password.count >= Self.minimumLength
        }
    }

    /// Whether asking for another code can do anything.
    var canResend: Bool { !busy && !codesRefused }

    func show(_ next: Step) {
        codesRefused = false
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
                try await sessions.signUp(email: email, password: password)
                codesRefused = false
                self.code = ""
                step = .verify
            case .verify:
                let session = try await sessions.verifyEmail(email: email, code: code, password: password)
                await finish(session.tokens, session.newAccount)
            case .forgot:
                try await sessions.requestPasswordReset(email: email)
                codesRefused = false
                self.code = ""
                password = ""
                step = .reset
            case .reset:
                let session = try await sessions.resetPassword(email: email, code: code, password: password)
                await finish(session.tokens, session.newAccount)
            }
        } catch {
            refused(error)
        }
    }

    /// Shows a refusal in the app's words, and rests the code buttons when
    /// the server takes no more codes for the address.
    func refused(_ failure: APIFailure) {
        if Self.refusesCodes(failure) { codesRefused = true }
        error = Self.message(for: failure, step: step)
    }

    /// Whether the server takes no more codes for the address for now.
    nonisolated static func refusesCodes(_ failure: APIFailure) -> Bool {
        if case .unexpected(_, let code?) = failure { return code == "too_many_wrong_codes" }
        return false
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
                try await sessions.signUp(email: trimmedEmail, password: password)
            } else {
                try await sessions.requestPasswordReset(email: trimmedEmail)
            }
            notice = String(localized: "We sent a new code.")
        } catch {
            refused(error)
        }
    }

    /// The server's reason in the app's words; the codes are in
    /// docs/AUTHENTICATION.md.
    nonisolated static func message(for failure: APIFailure, step: Step = .verify) -> String {
        switch failure {
        case .offline:
            return failure.message
        case .unexpected(_, let code?):
            switch code {
            case "invalid_email":
                return String(localized: "That doesn't look like an email address.")
            case "weak_password":
                return String(localized: "Use a password of 8 to 64 characters.")
            case "invalid_code":
                return String(localized: "That code isn't right or has expired.")
            case "invalid_credentials":
                return String(localized: "That email and password don't match.")
            case "too_many_attempts":
                // Wrong passwords pause the address; wrong codes spend the code.
                return step == .signIn
                    ? String(localized: "Too many tries. Wait 15 minutes, or reset your password.")
                    : String(localized: "Too many tries. Wait a few minutes, or ask for a new code.")
            case "too_many_wrong_codes":
                // A new code would not help.
                return String(localized: "Too many wrong codes today. Try again tomorrow.")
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
}
