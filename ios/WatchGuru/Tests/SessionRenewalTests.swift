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
        renew: @escaping @Sendable (String) async -> Renewal
    ) async -> WatchGuruClient {
        let client = WatchGuruClient(
            baseURL: URL(string: "http://localhost:1")!,
            tokens: store,
            renew: renew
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
            .unexpected(status: 429, message: nil),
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

    @Test("calls refused at the same moment share one renewal")
    func joined() async {
        let store = InMemoryTokenStore(tokens: old)
        let renewals = Counter()
        let fresh = new
        let client = await makeClient(store) { _ in
            renewals.increment()
            // The time a real request would take, so the others arrive while
            // it is under way.
            try? await Task.sleep(for: .milliseconds(100))
            return .renewed(fresh)
        }

        let reported = await withTaskGroup(of: APIFailure?.self) { group in
            for _ in 0..<8 {
                group.addTask { await client.recover(from: .unauthorised, sent: "old-access") }
            }
            var all: [APIFailure?] = []
            for await one in group { all.append(one) }
            return all
        }

        #expect(renewals.value == 1)
        #expect(reported.count == 8)
        #expect(reported.allSatisfy { $0 == nil })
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

    @Test(
        "any other status keeps the session",
        arguments: [400, 403, 404, 408, 429, 500, 502, 503, 504]
    )
    func otherStatusesKeepTheSession(status: Int) {
        // Never `.upstream` either: that sentence is about the catalogue,
        // which a refresh does not touch.
        #expect(SessionClient.renewal(for: response(status)) == .unavailable(.unexpected(status: status, message: nil)))
    }

    @Test("no connection during the refresh is offline, not a refusal")
    func transportFailureKeepsTheSession() {
        // The request may even have arrived and only the answer was lost.
        let wrapped = ErrorResponse.error(-1, nil, nil, URLError(.timedOut))
        #expect(SessionClient.renewal(for: wrapped) == .unavailable(.offline))
        // Even if the wrapper carried a 401: nothing came back from the server.
        let odd = ErrorResponse.error(401, nil, nil, URLError(.networkConnectionLost))
        #expect(SessionClient.renewal(for: odd) == .unavailable(.offline))
    }

    @Test("what a refused call reports once its renewal has answered")
    func reportAfterRenewal() {
        #expect(WatchGuruClient.failure(after: .renewed(new), of: .unauthorised) == nil)
        #expect(WatchGuruClient.failure(after: .refused, of: .unauthorised) == .unauthorised)
        #expect(WatchGuruClient.failure(after: .unavailable(.offline), of: .unauthorised) == .offline)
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
