import Foundation
import Testing
@testable import WatchGuru

/// The app opens the browser only on Plex's own sign-in page.
struct PlexSignInURLTests {

    @Test("Plex's sign-in page, as the server builds it, is accepted")
    func plexIsAccepted() throws {
        let url = try #require(URL(string:
            "https://app.plex.tv/auth#?clientID=watch-guru&code=abc"
            + "&context%5Bdevice%5D%5Bproduct%5D=Watch%20Guru"
            + "&forwardUrl=https%3A%2F%2Fwatch-guru-api.fly.dev%2Fapi%2Fv1%2Fstreaming%2Fplex%2Fcallback"))
        #expect(PlexAccountModel.isPlexSignInURL(url))
    }

    @Test("anything else is refused", arguments: [
        "http://app.plex.tv/auth",
        "https://app.plex.tv.example.com/auth",
        "https://evilplex.tv/auth",
        "watchguru://plex/callback",
    ])
    func othersAreRefused(_ string: String) throws {
        let url = try #require(URL(string: string))
        #expect(!PlexAccountModel.isPlexSignInURL(url))
    }
}
