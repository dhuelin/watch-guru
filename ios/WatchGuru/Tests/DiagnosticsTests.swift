import Foundation
import Testing
@testable import WatchGuru

/// Diagnostics (#323): what the request log keeps, and what a support mail
/// carries.
struct DiagnosticsTests {

    @Test func pathDropsTheQuery() {
        let url = URL(string: "https://api.example/api/v1/search?q=breaking%20bad&page=2")!
        #expect(APILog.safePath(url) == "/api/v1/search")
    }

    @Test func pathKeepsIdsAndWords() {
        let url = URL(string: "https://api.example/api/v1/titles/12345/seasons")!
        #expect(APILog.safePath(url) == "/api/v1/titles/12345/seasons")
    }

    @Test func pathMasksTokens() {
        let shared = URL(string: "https://api.example/api/v1/lists/shared/AbCdEf123456")!
        #expect(APILog.safePath(shared) == "/api/v1/lists/shared/•••")
        let hook = URL(string: "https://api.example/hooks/plex/s3cr3t")!
        #expect(APILog.safePath(hook) == "/hooks/•••/•••")
        let long = URL(string: "https://api.example/api/v1/things/a1b2c3d4e5f6a7b8c9")!
        #expect(APILog.safePath(long) == "/api/v1/things/•••")
    }

    @Test func pathMasksOtherPeoplesHandles() {
        let follow = URL(string: "https://api.example/api/v1/social/users/alice/follow")!
        #expect(APILog.safePath(follow) == "/api/v1/social/users/•••/follow")
        let device = URL(string: "https://api.example/api/v1/me/devices/abc")!
        #expect(APILog.safePath(device) == "/api/v1/me/devices/•••")
    }

    @Test func logKeepsTheLastFifty() {
        let log = APILog()
        let request = URLRequest(url: URL(string: "https://api.example/api/v1/me")!)
        for index in 0..<60 {
            let id = ObjectIdentifier(NSObject())
            log.began(id, at: Date(timeIntervalSince1970: Double(index)))
            log.finished(id, request: request, status: 200, at: Date(timeIntervalSince1970: Double(index) + 0.25))
        }
        let recent = log.recent()
        #expect(recent.count == APILog.capacity)
        #expect(recent.first?.date == Date(timeIntervalSince1970: 59))
        #expect(recent.first?.milliseconds == 250)
        #expect(recent.first?.method == "GET")
    }

    @Test func mailEncodesEverything() throws {
        let url = try #require(Diagnostics.mail(subject: "Hi & bye", body: "a=b\nc"))
        #expect(url.absoluteString == "mailto:support@moonwiselabs.com?subject=Hi%20%26%20bye&body=a%3Db%0Ac")
    }

    @Test func reportIsEnglishAndListsRequests() {
        let groups = [Diagnostics.Group(title: "Server", rows: [.init("Reachable", true)])]
        let entry = APILog.Entry(date: Date(timeIntervalSince1970: 0), method: "GET", path: "/api/v1/me", status: nil, milliseconds: 12)
        let report = Diagnostics.report(groups: groups, requests: [entry], now: Date(timeIntervalSince1970: 0))
        #expect(report.contains("## Server"))
        #expect(report.contains("Reachable: Yes"))
        #expect(report.contains("00:00:00 GET /api/v1/me no answer 12 ms"))
    }
}
