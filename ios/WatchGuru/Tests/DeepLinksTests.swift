import Foundation
import Testing
@testable import WatchGuru

/// Which links open a title (#225, #226).
struct DeepLinksTests {

    private func id(_ link: String) -> Int64? {
        DeepLinks.titleId(in: URL(string: link)!)
    }

    @Test func bareTitle() {
        #expect(id("watchguru://titles/42") == 42)
    }

    @Test func titleWithEpisode() {
        #expect(id("watchguru://titles/7/episodes/100") == 7)
    }

    @Test func otherHost() {
        #expect(id("watchguru://trakt/callback?code=1") == nil)
    }

    @Test func nonNumericId() {
        #expect(id("watchguru://titles/abc") == nil)
    }

    @Test func otherScheme() {
        #expect(id("https://titles/42") == nil)
        #expect(!DeepLinks.isOurs(URL(string: "com.googleusercontent.apps.x:/oauth")!))
    }

    @Test func noId() {
        #expect(id("watchguru://titles") == nil)
    }

    @Test func comingUp() {
        #expect(DeepLinks.isComingUp(URL(string: "watchguru://coming-up")!))
        #expect(!DeepLinks.isComingUp(URL(string: "watchguru://titles/42")!))
        #expect(!DeepLinks.isComingUp(URL(string: "https://coming-up")!))
        #expect(id("watchguru://coming-up") == nil)
    }
}
