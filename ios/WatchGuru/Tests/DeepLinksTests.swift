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

    @Test func sharedListPageOpensTheApp() {
        let page = URL(string: "https://watchguru.moonwiselabs.com/l/AbC-def_123456789012")!
        #expect(DeepLinks.isOurs(page))
        #expect(DeepLinks.sharedListToken(in: page) == "AbC-def_123456789012")
        #expect(DeepLinks.sharedListToken(in: URL(string: "watchguru://lists/shared/AbC-def_123456789012")!)
            == "AbC-def_123456789012")
        // Profiles, other hosts and bad tokens stay with the browser or go nowhere.
        #expect(!DeepLinks.isOurs(URL(string: "https://watchguru.moonwiselabs.com/u/fan")!))
        #expect(!DeepLinks.isOurs(URL(string: "https://example.com/l/AbC-def_123456789012")!))
        #expect(DeepLinks.sharedListToken(in: URL(string: "https://watchguru.moonwiselabs.com/l/short")!) == nil)
        #expect(id("https://watchguru.moonwiselabs.com/l/AbC-def_123456789012") == nil)
        #expect(DeepLinks.sharedListToken(in: URL(string: "https://WatchGuru.moonwiselabs.com/l/AbC-def_123456789012/")!)
            == "AbC-def_123456789012")
    }

    @Test func titlePageOpensTheAppByTMDBsNumber() {
        func title(_ link: String) -> ProviderTitle? { DeepLinks.sharedTitle(in: URL(string: link)!) }
        let series = DeepLinks.titleURL(isSeries: true, providerId: 95396)!
        #expect(series.absoluteString == "https://watchguru.moonwiselabs.com/t/tv/95396")
        #expect(DeepLinks.isOurs(series))
        #expect(DeepLinks.sharedTitle(in: series) == ProviderTitle(providerId: 95396, titleType: .tvSeries))
        #expect(title("https://WatchGuru.moonwiselabs.com/t/movie/949/")
            == ProviderTitle(providerId: 949, titleType: .movie))
        // Never read as one of our own ids.
        #expect(id("https://watchguru.moonwiselabs.com/t/tv/95396") == nil)
        for bad in ["t/person/1", "t/tv/0", "t/tv/abc", "t/tv", "t/tv/1/2", "l/tv/1"] {
            #expect(title("https://watchguru.moonwiselabs.com/" + bad) == nil)
        }
        #expect(title("https://example.com/t/tv/95396") == nil)
    }

    @MainActor
    @Test func openingATitlePageQueuesTheTitle() {
        let links = DeepLinks.shared
        defer { links.pendingSharedTitle = nil }
        #expect(links.open(URL(string: "https://watchguru.moonwiselabs.com/t/tv/95396")!))
        #expect(links.pendingSharedTitle == ProviderTitle(providerId: 95396, titleType: .tvSeries))
        #expect(links.pendingTitleId == nil)
        #expect(!links.open(URL(string: "https://watchguru.moonwiselabs.com/t/person/1")!))
    }

    @Test func profileLinkCarriesTheHandle() {
        func handle(_ link: String) -> String? { DeepLinks.profileHandle(in: URL(string: link)!) }
        #expect(handle("watchguru://profiles/film_fan") == "film_fan")
        #expect(handle("watchguru://profiles/film_fan/") == "film_fan")
        #expect(handle("watchguru://profiles/ab") == nil)
        #expect(handle("watchguru://profiles/film%20fan") == nil)
        #expect(handle("watchguru://profiles/film_fan/more") == nil)
        #expect(handle("watchguru://titles/42") == nil)
        #expect(handle("https://watchguru.moonwiselabs.com/u/film_fan") == nil)
        #expect(id("watchguru://profiles/12345") == nil)
    }
}
