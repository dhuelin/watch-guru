import Foundation
import Testing
@testable import WatchGuru

@MainActor
struct EmailSignInTests {

    /// The example of RFC 7636, appendix B.
    private static let rfcProof = DeviceProof(verifier: "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
    private static let rfcChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"

    private func model(
        _ sessions: any EmailSessions = SessionClient(baseURL: URL(string: "http://localhost:1")!),
        proof: DeviceProof = .make(),
        resendPause: Int = 0,
        finish: @escaping @MainActor (Tokens, Bool) async -> Void = { _, _ in }
    ) -> EmailSignInModel {
        EmailSignInModel(sessions: sessions, proof: proof, resendPause: resendPause, finish: finish)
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
                     "too_many_attempts", "too_many_codes", "account_conflict"]
        let generic = EmailSignInModel.message(for: .unexpected(status: 500, message: nil))
        let messages = codes.map { EmailSignInModel.message(for: .unexpected(status: 400, message: $0)) }
        #expect(!messages.contains(generic))
        #expect(Set(messages).count == codes.count)
        #expect(EmailSignInModel.message(for: .offline) == APIFailure.offline.message)
        // A paused sign-in points at a reset, not at a code there is none of.
        #expect(EmailSignInModel.message(for: .unexpected(status: 429, message: "too_many_attempts"), step: .signIn)
            != EmailSignInModel.message(for: .unexpected(status: 429, message: "too_many_attempts"), step: .verify))
    }

    @Test func aRefusalLeavesBothButtonsAndClearsWhenTheCodeChanges() {
        let flow = model()
        flow.show(.verify)
        flow.email = "someone@example.com"
        flow.code = "123456"
        #expect(flow.canSubmit)
        #expect(flow.canResend)

        // A spent code says to ask for a new one, so asking stays possible.
        let spent = APIFailure.unexpected(status: 429, message: "too_many_attempts")
        flow.refused(spent)
        #expect(flow.error == EmailSignInModel.message(for: spent, step: .verify))
        #expect(flow.canResend)
        // The refusal was about the old code.
        flow.code = "234567"
        #expect(flow.error == nil)
        #expect(flow.canSubmit)
    }

    // MARK: How long to wait (#506)

    @Test func aWaitIsRoundedUp() {
        #expect(EmailSignInModel.wait(1) == .minutes(1))
        #expect(EmailSignInModel.wait(61) == .minutes(2))
        #expect(EmailSignInModel.wait(14 * 60) == .minutes(15))
        #expect(EmailSignInModel.wait(15 * 60) == .minutes(15))
        #expect(EmailSignInModel.wait(56 * 60) == .hours(1))
        #expect(EmailSignInModel.wait(61 * 60) == .hours(2))
        #expect(EmailSignInModel.wait(24 * 3600) == .hours(24))
    }

    @Test func aPauseSaysHowLong() {
        let codes = APIFailure.paused(code: "too_many_codes", seconds: 1200)
        let tries = APIFailure.paused(code: "too_many_attempts", seconds: 900)
        #expect(EmailSignInModel.message(for: codes, step: .signUp).contains("20"))
        #expect(EmailSignInModel.message(for: tries, step: .signIn).contains("15"))
        // Only on the code step is there a code that still works.
        #expect(EmailSignInModel.message(for: codes, step: .verify).hasPrefix(
            EmailSignInModel.message(for: codes, step: .signUp) + " "))
        // A spent code is not a wait.
        #expect(EmailSignInModel.message(for: tries, step: .verify)
            == EmailSignInModel.message(for: .unexpected(status: 429, message: "too_many_attempts"), step: .verify))
    }

    @Test func theWaitIsReadFromTheAnswer() throws {
        let body = Data(#"{"status":429,"code":"too_many_codes"}"#.utf8)
        let url = try #require(URL(string: "https://example.invalid"))
        func refusal(_ headers: [String: String]) -> APIFailure {
            let response = HTTPURLResponse(url: url, statusCode: 429, httpVersion: nil, headerFields: headers)
            return SessionClient.refusal(for: .error(429, body, response, CocoaError(.coderReadCorrupt)))
        }
        #expect(refusal(["Retry-After": "7200"]) == .paused(code: "too_many_codes", seconds: 7200))
        #expect(refusal(["Retry-After": "Wed, 30 Dec 2026 10:00:00 GMT"])
            == .unexpected(status: 429, message: "too_many_codes"))
        #expect(refusal([:]) == .unexpected(status: 429, message: "too_many_codes"))
    }

    // MARK: The code step

    @Test func theLastDigitConfirmsASignUpButNotAReset() async {
        let flow = model(RecordingSessions())
        flow.show(.signUp)
        flow.email = "someone@example.com"
        flow.password = "a long password"
        await flow.submit()
        flow.code = "12345"
        #expect(!flow.isComplete(after: "1234"))
        flow.code = "123456"
        #expect(flow.isComplete(after: "12345"))
        #expect(!flow.isComplete(after: "654321"))
        flow.show(.reset)
        flow.password = "a new password"
        #expect(!flow.isComplete(after: "12345"))
    }

    @Test func anotherCodeWaitsAMomentUnlessTheLastOneIsSpent() async {
        let flow = model(RecordingSessions(), resendPause: 30)
        flow.show(.signUp)
        flow.email = "someone@example.com"
        flow.password = "a long password"
        #expect(!flow.awaitsCode)
        await flow.submit()
        #expect(flow.awaitsCode)
        #expect(flow.resendIn == 30)
        #expect(!flow.canResend)
        let spent = APIFailure.unexpected(status: 429, message: "too_many_attempts")
        flow.refused(spent)
        #expect(flow.canResend)

        // Every code of this flow is spent, so none "still works".
        let share = APIFailure.unexpected(status: 429, message: "too_many_codes")
        flow.refused(share)
        #expect(flow.error == EmailSignInModel.message(for: share, step: .signUp))

        // A new one clears the old digits and starts the pause again.
        flow.code = "123456"
        await flow.resendCode()
        #expect(flow.code.isEmpty)
        #expect(!flow.canResend)
    }

    @Test(.timeLimit(.minutes(1))) func thePauseEndsByItself() async throws {
        let flow = model(RecordingSessions(), resendPause: 1)
        flow.show(.forgot)
        flow.email = "someone@example.com"
        await flow.submit()
        #expect(!flow.canResend)
        while !flow.canResend { try await Task.sleep(for: .milliseconds(20)) }
    }

    @Test func afterThreeWrongCodesNoneIsSaidToWorkStill() async {
        let wrong = APIFailure.unexpected(status: 400, message: "invalid_code")
        let share = APIFailure.unexpected(status: 429, message: "too_many_codes")
        let flow = model(RecordingSessions())
        flow.show(.forgot)
        flow.email = "someone@example.com"
        await flow.submit()
        flow.refused(wrong)
        flow.refused(wrong)
        flow.refused(share)
        #expect(flow.error == EmailSignInModel.message(for: share, step: .reset))
        // The third uses the codes up, though the server says so only at the
        // fourth.
        flow.refused(wrong)
        flow.refused(share)
        #expect(flow.error == EmailSignInModel.message(for: share, step: .signUp))
    }

    @Test func aWrongCodeAfterTwoMailsPointsAtTheNewest() {
        let wrong = APIFailure.unexpected(status: 400, message: "invalid_code")
        let once = EmailSignInModel.message(for: wrong, codesAsked: 1)
        #expect(EmailSignInModel.message(for: wrong, codesAsked: 2).hasPrefix(once + " "))
    }

    // MARK: A code belongs to the flow that asked for it

    @Test func signingUpShowsTheChallengeAndConfirmsWithTheVerifier() async {
        let sessions = RecordingSessions()
        var finished: Tokens?
        let flow = model(sessions, proof: Self.rfcProof) { tokens, _ in finished = tokens }
        flow.show(.signUp)
        flow.email = " someone@example.com "
        flow.password = "a long password"
        await flow.submit()
        #expect(flow.step == .verify)
        await flow.resendCode()
        #expect(flow.notice != nil)
        flow.code = "12 34 56"
        await flow.submit()

        // Both mails' codes were asked for with the same challenge, and the
        // server saw nothing else of the proof until the code came back.
        let asked = RecordingSessions.Call(
            name: "signUp", email: "someone@example.com", password: "a long password",
            challenge: Self.rfcChallenge)
        let confirmed = RecordingSessions.Call(
            name: "verifyEmail", email: "someone@example.com", code: "123456", password: "a long password",
            verifier: Self.rfcProof.verifier)
        let calls = await sessions.calls
        #expect(calls == [asked, asked, confirmed])
        #expect(finished?.accessToken == "access")
    }

    @Test func aNewPasswordGoesBackWithTheProofItsCodeWasAskedWith() async {
        let sessions = RecordingSessions()
        var finished: Tokens?
        let flow = model(sessions, proof: Self.rfcProof) { tokens, _ in finished = tokens }
        flow.show(.forgot)
        flow.email = "someone@example.com"
        await flow.submit()
        #expect(flow.step == .reset)
        await flow.resendCode()
        flow.code = "654321"
        flow.password = "a new password"
        await flow.submit()

        let asked = RecordingSessions.Call(
            name: "requestPasswordReset", email: "someone@example.com", challenge: Self.rfcChallenge)
        let confirmed = RecordingSessions.Call(
            name: "resetPassword", email: "someone@example.com", code: "654321", password: "a new password",
            verifier: Self.rfcProof.verifier)
        let calls = await sessions.calls
        #expect(calls == [asked, asked, confirmed])
        #expect(finished?.accessToken == "access")
    }

    @Test func twoFlowsNeverShareAProof() async {
        let sessions = RecordingSessions()
        for _ in 0..<2 {
            let flow = model(sessions)
            flow.show(.signUp)
            flow.email = "someone@example.com"
            flow.password = "a long password"
            await flow.submit()
        }

        let challenges = await sessions.calls.map(\.challenge)
        #expect(challenges.count == 2)
        #expect(challenges[0] != challenges[1])
    }

    @Test func anAddressThatWasSentItsShareOfCodesIsToldSoAndStaysWhereItIs() async {
        let refusal = APIFailure.unexpected(status: 429, message: "too_many_codes")
        let sessions = RecordingSessions()
        await sessions.refuseCodes(with: refusal)
        let flow = model(sessions)
        flow.show(.signUp)
        flow.email = "someone@example.com"
        flow.password = "a long password"
        await flow.submit()

        #expect(flow.step == .signUp)
        #expect(flow.error == EmailSignInModel.message(for: refusal, step: .signUp))
        #expect(!flow.busy)
    }

    @Test func whenNoFurtherCodeIsSentTheOneAlreadyHereCanStillBeConfirmed() async {
        let refusal = APIFailure.unexpected(status: 429, message: "too_many_codes")
        let sessions = RecordingSessions()
        var finished: Tokens?
        let flow = model(sessions) { tokens, _ in finished = tokens }
        flow.show(.signUp)
        flow.email = "someone@example.com"
        flow.password = "a long password"
        await flow.submit()
        await sessions.refuseCodes(with: refusal)
        await flow.resendCode()

        #expect(flow.step == .verify)
        #expect(flow.error == EmailSignInModel.message(for: refusal))
        flow.code = "123456"
        #expect(flow.canSubmit)
        await flow.submit()
        #expect(finished?.accessToken == "access")
    }
}

/// Stands in for the server: keeps what each call was given, and answers a
/// session.
private actor RecordingSessions: EmailSessions {

    struct Call: Equatable, Sendable {
        var name: String
        var email: String
        var code: String?
        var password: String?
        var challenge: String?
        var verifier: String?
    }

    private(set) var calls: [Call] = []
    private var codeRefusal: APIFailure?

    /// From now on, asking for a code is refused.
    func refuseCodes(with refusal: APIFailure) { codeRefusal = refusal }

    private let session = (
        tokens: Tokens(accessToken: "access", refreshToken: "refresh", expiresIn: 900), newAccount: true)

    func signUp(email: String, password: String, proof: DeviceProof) async throws(APIFailure) {
        if let codeRefusal { throw codeRefusal }
        calls.append(Call(name: "signUp", email: email, password: password, challenge: proof.challenge))
    }

    func verifyEmail(
        email: String, code: String, password: String, proof: DeviceProof
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        calls.append(Call(name: "verifyEmail", email: email, code: code, password: password, verifier: proof.verifier))
        return session
    }

    func signIn(email: String, password: String) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        throw .unexpected(status: 401, message: "invalid_credentials")
    }

    func requestPasswordReset(email: String, proof: DeviceProof) async throws(APIFailure) {
        if let codeRefusal { throw codeRefusal }
        calls.append(Call(name: "requestPasswordReset", email: email, challenge: proof.challenge))
    }

    func resetPassword(
        email: String, code: String, password: String, proof: DeviceProof
    ) async throws(APIFailure) -> (tokens: Tokens, newAccount: Bool) {
        calls.append(Call(name: "resetPassword", email: email, code: code, password: password, verifier: proof.verifier))
        return session
    }
}
