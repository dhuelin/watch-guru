import Foundation
import Testing
@testable import WatchGuru

@MainActor
struct EmailSignInTests {

    private func model() -> EmailSignInModel {
        EmailSignInModel(sessions: SessionClient(baseURL: URL(string: "http://localhost:1")!)) { _, _ in }
    }

    @Test func signInNeedsAnAddressAndAPassword() {
        let flow = model()
        #expect(!flow.canSubmit)
        flow.email = "  someone@example.com "
        #expect(!flow.canSubmit)
        flow.password = "x"
        #expect(flow.canSubmit)
        #expect(flow.trimmedEmail == "someone@example.com")
    }

    @Test func signUpWantsEightCharacters() {
        let flow = model()
        flow.show(.signUp)
        flow.email = "someone@example.com"
        flow.password = "1234567"
        #expect(!flow.canSubmit)
        flow.password = "12345678"
        #expect(flow.canSubmit)
    }

    @Test func switchingStepsClearsThePasswordWhereItMeansSomethingElse() {
        let flow = model()
        flow.password = "typed for sign in"
        flow.show(.forgot)
        #expect(flow.password.isEmpty)
        #expect(flow.step == .forgot)
    }

    @Test func everyServerCodeHasItsOwnWords() {
        let codes = ["invalid_email", "weak_password", "invalid_code", "invalid_credentials",
                     "too_many_attempts", "account_conflict"]
        let generic = EmailSignInModel.message(for: .unexpected(status: 500, message: nil))
        let messages = codes.map { EmailSignInModel.message(for: .unexpected(status: 400, message: $0)) }
        #expect(!messages.contains(generic))
        #expect(Set(messages).count == codes.count)
        #expect(EmailSignInModel.message(for: .offline) == APIFailure.offline.message)
        // A paused sign-in points at a reset, not at a code there is none of.
        #expect(EmailSignInModel.message(for: .unexpected(status: 429, message: "too_many_attempts"), step: .signIn)
            != EmailSignInModel.message(for: .unexpected(status: 429, message: "too_many_attempts"), step: .verify))
    }
}
