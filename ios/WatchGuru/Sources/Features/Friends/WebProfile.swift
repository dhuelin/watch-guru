import Foundation

/// The public web page of a profile whose owner turned on "Show my profile on
/// the web" (#258), served by website/ in this repository.
enum WebProfile {
    static let base = "https://watchguru.huelin.dev/u/"

    static func url(handle: String) -> URL? {
        guard let escaped = handle.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(["_"])) else {
            return nil
        }
        return URL(string: base + escaped)
    }
}
