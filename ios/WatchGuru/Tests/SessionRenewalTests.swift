import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Renewing the session when a call comes back refused (#406).
///
/// The rule under test: only a refused refresh ends the session. A refresh that
/// could not be made (no connection, a server error during a deploy, an answer
/// that cannot be read) says nothing about the token, so the session is kept
/// and the call fails as what stopped the renewal. Treating both alike signed
/// out everyone who opened the app while the server was restarting.
struct SessionRenewalTests {

    private let old = Tokens(accessToken: "old-access", refreshToken: "refresh-1", expiresIn: 900)
    private let new = Tokens(accessToken: "new-access", refreshToken: "refresh-2", expiresIn: 900)

    private func makeClient(
        _ store: InMemoryTokenStore,
        lost: Counter = Counter(),
        backgroundTime: (@Sendable () async -> @Sendable () -> Void)? = nil,
        renew: @escaping @Sendable (String) async -> Renewal
    ) async -> WatchGuruClient {
        let client = WatchGuruClient(
            baseURL: URL(string: "http://localhost:1")!,
            tokens: store,
            renew: renew,
            backgroundTime: backgroundTime
        )
        await client.setOnSessionLost { lost.increment() }
        return client
    }

    // MARK: A refused call and its renewal

    @Test("a renewed session is stored and the call is tried again")
    func renewed() async {
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let fresh = new
        let client = await makeClient(store, lost: lost) { presented in
            #expect(presented == "refresh-1")
            return .renewed(fresh)
        }

        let reported = await client.recover(from: .unauthorised, sent: "old-access")

        // Nil: nothing to report, the call goes out once more.
        #expect(reported == nil)
        // The rotated refresh token is what the next renewal must present.
        #expect(store.tokens()?.refreshToken == "refresh-2")
        #expect(lost.value == 0)
    }

    @Test("a renewal has the system's time until the new session is stored, whatever comes of it")
    func inBackgroundTime() async {
        let fresh = new
        for answer in [Renewal.renewed(fresh), .refused, .unanswered] {
            let store = InMemoryTokenStore(tokens: old)
            let begun = Counter()
            let ended = Counter()
            let storedByThen = InMemoryTokenStore()
            let client = await makeClient(store, backgroundTime: {
                begun.increment()
                return {
                    ended.increment()
                    if let now = store.tokens() { storedByThen.save(now) }
                }
            }, renew: { _ in
                #expect(begun.value == 1)
                #expect(ended.value == 0)
                return answer
            })

            _ = await client.recover(from: .unauthorised, sent: "old-access")

            #expect(begun.value == 1)
            #expect(ended.value == 1)
            #expect(storedByThen.tokens() == store.tokens())
            if answer == .renewed(fresh) { #expect(storedByThen.tokens() == fresh) }
        }
    }

    @Test("a refused refresh ends the session, once")
    func refused() async {
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let client = await makeClient(store, lost: lost) { _ in .refused }

        let reported = await client.recover(from: .unauthorised, sent: "old-access")

        #expect(reported == .unauthorised)
        #expect(store.tokens() == nil)
        #expect(lost.value == 1)
    }

    @Test(
        "a renewal that could not be made keeps the session and fails the call as what stopped it",
        arguments: [
            APIFailure.offline,
            .unexpected(status: 500, message: nil),
            .unexpected(status: 503, message: nil),
            .unexpected(status: nil, message: "unreadable"),
        ]
    )
    func unavailable(stoppedBy: APIFailure) async {
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let client = await makeClient(store, lost: lost) { _ in .unavailable(stoppedBy) }

        let reported = await client.recover(from: .unauthorised, sent: "old-access")

        // Not `.unauthorised`: the screen shows its offline state or tries
        // again, and nothing asks the user to sign in.
        #expect(reported == stoppedBy)
        #expect(store.tokens() == old)
        #expect(lost.value == 0)
    }

    @Test("a renewal that got no answer keeps the session and fails the call as offline")
    func unanswered() async {
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let client = await makeClient(store, lost: lost) { _ in .unanswered }

        let reported = await client.recover(from: .unauthorised, sent: "old-access")

        #expect(reported == .offline)
        #expect(store.tokens() == old)
        #expect(lost.value == 0)
    }

    @Test("a call of one account is not sent again as another")
    func anotherAccount() async {
        // Anna deletes her account, her session ends meanwhile and Ben signs
        // in. The refusal that comes then must not delete his (#682).
        func session(_ account: String, _ issued: Int) -> Tokens {
            let claims = Data(#"{"sub":"\#(account)","iat":\#(issued)}"#.utf8).base64EncodedString()
                .replacingOccurrences(of: "=", with: "")
            return Tokens(accessToken: "e30.\(claims).c2ln", refreshToken: "\(account)-\(issued)", expiresIn: 900)
        }
        let anna = session("anna", 1)
        let ben = session("ben", 2)

        // Ben signed in before the refusal.
        let store = InMemoryTokenStore(tokens: ben)
        let early = await makeClient(store) { _ in .unavailable(.offline) }
        #expect(await early.recover(from: .unauthorised, sent: anna.accessToken) == .unauthorised)
        #expect(await early.recover(from: .unauthorised, sent: session("ben", 1).accessToken) == nil)
        #expect(store.tokens() == ben)

        // Ben signed in while Anna's session was being renewed.
        store.save(anna)
        let renewed = session("anna", 3)
        let late = await makeClient(store) { _ in
            store.save(ben)
            return .renewed(renewed)
        }
        #expect(await late.recover(from: .unauthorised, sent: anna.accessToken) == .unauthorised)
        #expect(store.tokens() == ben)
    }

    @Test("the next call tries again after a renewal that could not be made")
    func triesAgain() async {
        let store = InMemoryTokenStore(tokens: old)
        let answers = Answers([.unavailable(.offline), .renewed(new)])
        let client = await makeClient(store) { token in await answers.next(token) }

        let first = await client.recover(from: .unauthorised, sent: "old-access")
        let second = await client.recover(from: .unauthorised, sent: "old-access")

        #expect(first == .offline)
        #expect(second == nil)
        // The same refresh token both times: the server answers a repeat
        // within its grace window, for when only the answer was lost.
        let presented = await answers.presented
        #expect(presented == ["refresh-1", "refresh-1"])
        #expect(store.tokens()?.refreshToken == "refresh-2")
    }

    /// Eight calls refused at once, and what each of them reported.
    private func refusedTogether(_ client: WatchGuruClient) async -> [APIFailure?] {
        await withTaskGroup(of: APIFailure?.self) { group in
            for _ in 0..<8 {
                group.addTask { await client.recover(from: .unauthorised, sent: "old-access") }
            }
            var all: [APIFailure?] = []
            for await one in group { all.append(one) }
            return all
        }
    }

    /// The time a real request would take, and more, so that the other calls
    /// arrive while the renewal is under way.
    private static let underWay: Duration = .milliseconds(500)

    @Test("calls refused at the same moment share one renewal")
    func joined() async {
        let store = InMemoryTokenStore(tokens: old)
        let renewals = Counter()
        let fresh = new
        let client = await makeClient(store) { _ in
            renewals.increment()
            try? await Task.sleep(for: SessionRenewalTests.underWay)
            return .renewed(fresh)
        }

        let reported = await refusedTogether(client)

        #expect(renewals.value == 1)
        #expect(reported.count == 8)
        #expect(reported.allSatisfy { $0 == nil })
    }

    @Test("calls that share a renewal that could not be made all fail as what stopped it")
    func joinedUnavailable() async {
        // The strict one of the three: a call that did not join would start a
        // renewal of its own, and the count would say so.
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let renewals = Counter()
        let stoppedBy = APIFailure.unexpected(status: 503, message: nil)
        let client = await makeClient(store, lost: lost) { _ in
            renewals.increment()
            try? await Task.sleep(for: SessionRenewalTests.underWay)
            return .unavailable(stoppedBy)
        }

        let reported = await refusedTogether(client)

        #expect(renewals.value == 1)
        #expect(reported.count == 8)
        #expect(reported.allSatisfy { $0 == stoppedBy })
        #expect(store.tokens() == old)
        #expect(lost.value == 0)
    }

    @Test("calls that share a refused renewal are all refused, and the session is lost once")
    func joinedRefused() async {
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let renewals = Counter()
        let client = await makeClient(store, lost: lost) { _ in
            renewals.increment()
            try? await Task.sleep(for: SessionRenewalTests.underWay)
            return .refused
        }

        let reported = await refusedTogether(client)

        #expect(renewals.value == 1)
        #expect(reported.count == 8)
        #expect(reported.allSatisfy { $0 == .unauthorised })
        #expect(store.tokens() == nil)
        #expect(lost.value == 1)
    }

    @Test("a call refused with a token that has since been replaced does not renew again")
    func alreadyRenewed() async {
        let store = InMemoryTokenStore(tokens: new)
        let renewals = Counter()
        let client = await makeClient(store) { _ in
            renewals.increment()
            return .refused
        }

        let reported = await client.recover(from: .unauthorised, sent: "old-access")

        #expect(reported == nil)
        #expect(renewals.value == 0)
    }

    @Test("a failure that is not a refusal is reported as it is")
    func otherFailures() async {
        let store = InMemoryTokenStore(tokens: old)
        let renewals = Counter()
        let client = await makeClient(store) { _ in
            renewals.increment()
            return .refused
        }

        for failure in [APIFailure.offline, .notFound, .upstream, .unexpected(status: 500, message: nil)] {
            let reported = await client.recover(from: failure, sent: "old-access")
            #expect(reported == failure)
        }
        #expect(renewals.value == 0)
        #expect(store.tokens() == old)
    }

    @Test("a refusal does not end a session the user started while it was on its way")
    func refusedAfterSigningInAgain() async {
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let other = Tokens(accessToken: "other-access", refreshToken: "other-refresh", expiresIn: 900)
        let client = await makeClient(store, lost: lost) { _ in
            // Signed out and in again during the renewal.
            store.save(other)
            return .refused
        }

        _ = await client.recover(from: .unauthorised, sent: "old-access")

        #expect(store.tokens()?.refreshToken == "other-refresh")
        #expect(lost.value == 0)
    }

    @Test("an answer that arrives after signing out does not sign back in")
    func renewedAfterSigningOut() async {
        let store = InMemoryTokenStore(tokens: old)
        let lost = Counter()
        let fresh = new
        let client = await makeClient(store, lost: lost) { _ in
            store.clear()
            return .renewed(fresh)
        }

        _ = await client.recover(from: .unauthorised, sent: "old-access")

        #expect(store.tokens() == nil)
        // Signing out is not a lost session.
        #expect(lost.value == 0)
    }

    // MARK: What a failed refresh says about the session

    private func response(_ status: Int) -> ErrorResponse {
        .error(status, nil, nil, NSError(domain: "test", code: status))
    }

    @Test("a 401 from the refresh is the refusal that ends the session")
    func onlyA401Refuses() {
        #expect(SessionClient.renewal(for: response(401)) == .refused)
    }

    @Test("a server error from the refresh keeps the session", arguments: [500, 502, 503, 504])
    func serverErrorsKeepTheSession(status: Int) {
        // Never `.upstream`: that sentence is about the catalogue, which a
        // refresh does not touch.
        #expect(SessionClient.renewal(for: response(status)) == .unavailable(.unexpected(status: status, message: nil)))
    }

    @Test(
        "the refresh's own 4xx keeps the session and never reaches the call",
        arguments: [400, 403, 404, 408, 429]
    )
    func otherRefusalsKeepTheSession(status: Int) {
        // A 403 comes from something in between, a 404 from a wrong address, a
        // 429 from a busy minute: none is the server judging the token. And
        // none is the server's answer to the call that needed the renewal, so
        // the status stays here. Passed on, a queued mark would be dropped
        // for good because the refresh, not the mark, was answered 429.
        guard case .unavailable(.unexpected(let passedOn, _)) = SessionClient.renewal(for: response(status)) else {
            Issue.record("a \(status) from the refresh should be a renewal that could not be made")
            return
        }
        #expect(passedOn == nil)
    }

    @Test("a refresh that may have arrived, but got no answer, is told apart")
    func noAnswer() {
        let timedOut = ErrorResponse.error(-1, nil, nil, URLError(.timedOut))
        #expect(SessionClient.renewal(for: timedOut) == .unanswered)
        // Even if the wrapper carried a 401: nothing came back from the server.
        let dropped = ErrorResponse.error(401, nil, nil, URLError(.networkConnectionLost))
        #expect(SessionClient.renewal(for: dropped) == .unanswered)
    }

    @Test("a connection that was never made is offline, not a refusal and not a lost answer")
    func neverSent() {
        // Nothing reached the server, so there is no answer to ask for again,
        // and the screen should show its offline state without a wait.
        for code in [URLError.Code.notConnectedToInternet, .cannotFindHost, .cannotConnectToHost, .dataNotAllowed] {
            let wrapped = ErrorResponse.error(-1, nil, nil, URLError(code))
            #expect(SessionClient.renewal(for: wrapped) == .unavailable(.offline))
        }
    }

    // MARK: One repeat, within a time limit

    @Test("a refresh that got no answer is repeated once, with the same token")
    func repeatedOnce() async {
        // The request may have arrived and only the answer been lost. The
        // server answers a repeat for a short while, so it is made now and
        // not left to the user's next tap.
        let fresh = new
        let answers = Answers([.unanswered, .renewed(fresh)])

        let outcome = await SessionClient.renewal(repeatedAfter: .milliseconds(1)) {
            await answers.next("refresh-1")
        }

        #expect(outcome == .renewed(fresh))
        let presented = await answers.presented
        #expect(presented == ["refresh-1", "refresh-1"])
    }

    @Test("a refresh that still gets no answer is not repeated for ever")
    func repeatedOnlyOnce() async {
        let fresh = new
        let answers = Answers([.unanswered, .unanswered, .renewed(fresh)])

        let outcome = await SessionClient.renewal(repeatedAfter: .milliseconds(1)) {
            await answers.next("refresh-1")
        }

        #expect(outcome == .unanswered)
        let presented = await answers.presented
        #expect(presented.count == 2)
    }

    @Test(
        "an answer, whatever it says, is not asked for again",
        arguments: [
            Renewal.refused,
            .unavailable(.offline),
            .unavailable(.unexpected(status: 503, message: nil)),
        ]
    )
    func answeredIsNotRepeated(answer: Renewal) async {
        let answers = Answers([answer, .refused])

        let outcome = await SessionClient.renewal(repeatedAfter: .milliseconds(1)) {
            await answers.next("refresh-1")
        }

        #expect(outcome == answer)
        let presented = await answers.presented
        #expect(presented.count == 1)
    }

    @Test("a refresh that takes too long is given up, so its repeat is still in time")
    func timeLimit() async {
        let slow = await SessionClient.answer(within: .milliseconds(50)) { () async -> Int in
            // Ends early when it is cancelled, as the real request does.
            try? await Task.sleep(for: .seconds(30))
            return 1
        }
        #expect(slow == nil)

        let quick = await SessionClient.answer(within: .seconds(30)) { () async -> Int in 2 }
        #expect(quick == 2)
    }

    @Test("what a refused call reports once its renewal has answered")
    func reportAfterRenewal() {
        #expect(WatchGuruClient.failure(after: .renewed(new), of: .unauthorised) == nil)
        #expect(WatchGuruClient.failure(after: .refused, of: .unauthorised) == .unauthorised)
        #expect(WatchGuruClient.failure(after: .unavailable(.offline), of: .unauthorised) == .offline)
        #expect(WatchGuruClient.failure(after: .unanswered, of: .unauthorised) == .offline)
    }
}

/// A count that closures on any thread can add to.
private final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0

    func increment() {
        lock.lock()
        count += 1
        lock.unlock()
    }

    var value: Int {
        lock.lock()
        defer { lock.unlock() }
        return count
    }
}

/// Renewal answers handed out in order, and what was presented for each.
private actor Answers {
    private var remaining: [Renewal]
    private(set) var presented: [String] = []

    init(_ answers: [Renewal]) { remaining = answers }

    func next(_ token: String) -> Renewal {
        presented.append(token)
        return remaining.isEmpty ? .refused : remaining.removeFirst()
    }
}
