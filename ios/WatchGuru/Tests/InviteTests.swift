import Testing
import WatchGuruAPI
@testable import WatchGuru

/// What "Invite friends" shares (#467): one link, and it is in the text.
struct InviteTests {

    private let app = "https://watchguru.moonwiselabs.com/get?src=invite"

    private func own(webProfile: Bool? = nil, hidden: Bool = false, visibility: Visibility = .approved) -> OwnSocialProfileResponse {
        OwnSocialProfileResponse(
            followers: 0, following: 0, guidelinesAccepted: true, handle: "film_fan", hidden: hidden, name: "Ann",
            pendingRequests: 0, shareWatching: false, unseenRecommendations: 0, visibility: visibility,
            webProfile: webProfile)
    }

    @Test("without a profile the link is the app's")
    func withoutAProfile() throws {
        let item = try #require(Invite.item(from: nil))
        #expect(item.url.absoluteString == app)
        #expect(item.text?.contains(app) == true)
        #expect(item.text?.contains("@") == false)
    }

    @Test("a profile gives its handle, and its page once that is on the web")
    func withAProfile() throws {
        let unpublished = try #require(Invite.item(from: own()))
        #expect(unpublished.url.absoluteString == app)
        #expect(unpublished.text?.contains("@film_fan") == true)

        let page = "https://watchguru.moonwiselabs.com/u/film_fan"
        let published = try #require(Invite.item(from: own(webProfile: true)))
        #expect(published.url.absoluteString == page)
        #expect(published.text?.contains(page) == true)
    }

    @Test("a profile nobody can follow is not handed out")
    func hidden() throws {
        for profile in [own(webProfile: true, hidden: true), own(webProfile: true, visibility: .onlyMe)] {
            let item = try #require(Invite.item(from: profile))
            #expect(item.url.absoluteString == app)
            #expect(item.text?.contains("film_fan") == false)
        }
    }
}
