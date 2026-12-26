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
                     "too_many_attempts", "too_many_wrong_codes", "account_conflict"]
        let generic = EmailSignInModel.message(for: .unexpected(status: 500, message: nil))
        let messages = codes.map { EmailSignInModel.message(for: .unexpected(status: 400, message: $0)) }
        #expect(!messages.contains(generic))
        #expect(Set(messages).count == codes.count)
        #expect(EmailSignInModel.message(for: .offline) == APIFailure.offline.message)
        // A paused sign-in points at a reset, not at a code there is none of.
        #expect(EmailSignInModel.message(for: .unexpected(status: 429, message: "too_many_attempts"), step: .signIn)
            != EmailSignInModel.message(for: .unexpected(status: 429, message: "too_many_attempts"), step: .verify))
    }

    @Test func whenTheServerTakesNoMoreCodesConfirmingAndAskingAgainBothRest() {
        let flow = model()
        flow.show(.verify)
        flow.email = "someone@example.com"
        flow.code = "123456"
        #expect(flow.canSubmit)
        #expect(flow.canResend)

        // A wrong code is an ordinary refusal: both stay available.
        flow.refused(.unexpected(status: 400, message: "invalid_code"))
        #expect(flow.canSubmit)
        #expect(flow.canResend)
        flow.code = "234567"
        #expect(flow.error == nil)

        let refusal = APIFailure.unexpected(status: 429, message: "too_many_wrong_codes")
        flow.refused(refusal)
        #expect(!flow.canSubmit)
        #expect(!flow.canResend)
        // Typing another code changes neither, and the reason stays in view.
        flow.code = "654321"
        #expect(!flow.canSubmit)
        #expect(flow.error == EmailSignInModel.message(for: refusal))

        // Starting over is a new start.
        flow.show(.signIn)
        #expect(!flow.codesRefused)
        #expect(flow.error == nil)
    }
}
