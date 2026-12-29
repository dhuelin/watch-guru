import Testing
@testable import WatchGuru

/// The links under share cards name sources that website/src/get.js counts (#429).
struct ShareCardLinkTests {

    @Test func eachCardSaysWhichCardItWas() {
        #expect(ShareCardKind.allCases.map(\.appLink) == [
            "https://watchguru.moonwiselabs.com/get?src=card_stats",
            "https://watchguru.moonwiselabs.com/get?src=card_favourites",
            "https://watchguru.moonwiselabs.com/get?src=card_log",
            "https://watchguru.moonwiselabs.com/get?src=card_wrap",
        ])
    }
}
