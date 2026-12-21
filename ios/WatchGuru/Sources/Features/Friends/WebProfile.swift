import Foundation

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
