import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The update prompt (#327): when it blocks, when it suggests, and when it
/// stays quiet.
struct AppUpdateTests {

    private let store = URL(string: "https://apps.apple.com/app/id1")!

    private func versions(_ minimum: String?, _ recommended: String?) -> AppVersionResponse {
        AppVersionResponse(minimumVersion: minimum, recommendedVersion: recommended, storeUrl: store.absoluteString)
    }

    @Test("versions compare number by number")
    func compares() {
        #expect(AppVersion.isOlder("1.9", than: "1.10"))
        #expect(!AppVersion.isOlder("1.2.0", than: "1.2"))
        #expect(!AppVersion.isOlder("2.0", than: "1.99.9"))
        #expect(AppVersion.isOlder("1.0.1", than: "1.0.2"))
    }

    @Test("below the minimum, the app must be updated")
    func required() {
        #expect(AppUpdate.need(for: versions("1.2.0", nil), current: "1.1.9", dismissed: nil) == .required(storeURL: store))
        #expect(AppUpdate.need(for: versions("1.0.0", nil), current: "1.0", dismissed: nil) == .none)
        #expect(AppUpdate.need(for: versions("1.0.1", nil), current: "1.0.1-debug", dismissed: nil) == .none)
    }

    @Test("below the recommended version, it suggests once per version")
    func recommended() {
        let v = versions(nil, "1.3")
        #expect(AppUpdate.need(for: v, current: "1.2", dismissed: nil) == .recommended(version: "1.3", storeURL: store))
        #expect(AppUpdate.need(for: v, current: "1.2", dismissed: "1.3") == .none)
        #expect(AppUpdate.need(for: versions(nil, "1.4"), current: "1.2", dismissed: "1.3")
                == .recommended(version: "1.4", storeURL: store))
    }

    @Test("an up-to-date app or no versions says nothing")
    func quiet() {
        #expect(AppUpdate.need(for: versions("1.0", "1.1"), current: "1.1", dismissed: nil) == .none)
        #expect(AppUpdate.need(for: versions(nil, nil), current: "0.1", dismissed: nil) == .none)
    }
}
