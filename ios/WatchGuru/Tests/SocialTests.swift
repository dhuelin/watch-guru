import XCTest
import WatchGuruAPI
@testable import WatchGuru

/// How social refusals are read, and how names and handles are shown.
final class SocialTests: XCTestCase {

    func testARefusalCarriesTheServersReason() throws {
        let body = try XCTUnwrap(#"{"status":409,"detail":"That handle is taken.","code":"handle_taken"}"#.data(using: .utf8))
        let failure = WatchGuruClient.failure(for: ErrorResponse.error(409, body, nil, NSError(domain: "test", code: 0)))
        XCTAssertEqual(failure.socialCode, "handle_taken")
    }

    func testAForbiddenListIsNotTakenForAnExpiredSession() throws {
        let body = try XCTUnwrap(#"{"status":403,"code":"connections_private"}"#.data(using: .utf8))
        let failure = WatchGuruClient.failure(for: ErrorResponse.error(403, body, nil, NSError(domain: "test", code: 0)))
        XCTAssertNotEqual(failure, .unauthorised)
        XCTAssertEqual(failure.socialCode, "connections_private")
    }

    func testFailuresWithoutACodeMapAsBefore() {
        let failure = WatchGuruClient.failure(for: ErrorResponse.error(404, nil, nil, NSError(domain: "test", code: 0)))
        XCTAssertEqual(failure, .notFound)
        XCTAssertNil(failure.socialCode)
        XCTAssertNil(APIFailure.unexpected(status: nil, message: "socket closed").socialCode)
        // A request that was cut off is no refusal, whatever the system calls it.
        XCTAssertNil(WatchGuruClient.failure(for: URLError(.cancelled)).socialCode)
        XCTAssertNil(APIFailure.unexpected(status: -999, message: "cancelled").socialCode)
    }

    func testAHandleIsCleanedAsItIsTyped() {
        XCTAssertEqual(EditSocialProfileView.cleanHandle("@Walt_White"), "walt_white")
        XCTAssertEqual(EditSocialProfileView.cleanHandle(" walt white 99! "), "waltwhite99")
        XCTAssertEqual(EditSocialProfileView.cleanHandle(String(repeating: "a", count: 40)).count, 30)
    }

    func testTheAvatarShowsTheFirstCharacter() {
        XCTAssertEqual(Avatar.initial("walter"), "W")
        XCTAssertEqual(Avatar.initial("  émile"), "É")
        XCTAssertEqual(Avatar.initial("   "), "#")
        XCTAssertEqual(Avatar.initial("🎬 Film club"), "🎬")
    }

    func testTheAvatarColourIsStableAcrossLaunches() {
        XCTAssertEqual(Avatar.stableHash("walt"), Avatar.stableHash("walt"))
        XCTAssertGreaterThanOrEqual(Avatar.stableHash(String(repeating: "z", count: 200)), 0)
    }

    func testANameIsCutAsTheServerCountsIt() {
        XCTAssertEqual(EditSocialProfileView.prefix("abc", scalars: 50), "abc")
        // A flag is two code points: 49 letters leave room for none.
        let name = String(repeating: "a", count: 49) + "🇨🇭"
        XCTAssertEqual(EditSocialProfileView.prefix(name, scalars: 50), String(repeating: "a", count: 49))
    }
}
