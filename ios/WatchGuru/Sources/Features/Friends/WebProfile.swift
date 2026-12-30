import Foundation
import WatchGuruAPI

/// The public web page of a profile whose owner turned on "Show my profile on
/// the web" (#258), served by website/ in this repository. Android has the
/// same base in ui/social/WebProfile.kt; change both with website/.
enum WebProfile {
    static let base = "https://watchguru.moonwiselabs.com/u/"

    static func url(handle: String) -> URL? {
        guard let escaped = handle.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(["_"])) else {
            return nil
        }
        return URL(string: base + escaped)
    }
}

/// What "Invite friends" shares (#467): a sentence with one link, to the
/// inviter's page on the web if they have one, and to the app otherwise. The
/// same on Android (ui/social/WebProfile.kt).
enum Invite {
    static func item(from own: OwnSocialProfileResponse?) -> ShareItem? {
        guard let own, canBeFollowed(own) else {
            return app.map { ShareItem(
                url: $0, text: String(localized: "I keep track of what I watch with Watch Guru: \($0.absoluteString)")) }
        }
        let page = own.webProfile == true ? WebProfile.url(handle: own.handle) : nil
        return (page ?? app).map { ShareItem(url: $0, text: String(
            localized: "I keep track of what I watch with Watch Guru. Follow me there, I'm @\(own.handle): \($0.absoluteString)")) }
    }

    /// Nobody finds one a moderator has hidden, or one that is for its owner
    /// only: that handle is not the app's to hand out.
    private static func canBeFollowed(_ own: OwnSocialProfileResponse) -> Bool {
        !own.hidden && (own.visibility == .approved || own.visibility == .everyone)
    }

    /// "invite" is one of the sources website/src/get.js counts.
    private static let app = URL(string: "https://\(ShareCardKind.appAddress)?src=invite")
}
