import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// What a sign-in sends to the backend.
struct SessionExchangeTests {

    private let server = StubServer()

    init() {
        server.answers { _ in
            .json(SessionResponse(
                accessToken: "access", expiresIn: 900, newAccount: true, refreshToken: "refresh",
                refreshTokenExpiresAt: Date(timeIntervalSince1970: 1_800_000_000), tokenType: "Bearer"))
        }
    }

    private func fields(_ request: StubServer.Request?) -> [String: String] {
        guard let request else { return [:] }
        return (try? JSONSerialization.jsonObject(with: request.body) as? [String: String]) ?? [:]
    }

    @Test("Apple's authorization code goes along with its token (#419)")
    func appleSendsItsCode() async throws {
        let sessions = SessionClient(baseURL: server.baseURL, requests: StubRequests())

        let session = try await sessions.exchange(
            providerToken: "apple-token", nonce: "the-raw-nonce-value", authorizationCode: "c0de.0.x")

        #expect(session.newAccount)
        #expect(server.changes == ["POST /api/v1/auth/session"])
        #expect(fields(server.requests.first) == [
            "providerToken": "apple-token", "nonce": "the-raw-nonce-value", "authorizationCode": "c0de.0.x",
        ])
    }

    @Test("a sign-in without a code, such as Google's, leaves the field out")
    func othersSendNone() async throws {
        let sessions = SessionClient(baseURL: server.baseURL, requests: StubRequests())

        _ = try await sessions.exchange(providerToken: "google-token", nonce: "the-raw-nonce-value")

        #expect(fields(server.requests.first) == [
            "providerToken": "google-token", "nonce": "the-raw-nonce-value",
        ])
    }
}
