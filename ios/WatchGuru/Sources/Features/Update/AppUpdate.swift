import Foundation
import Observation
import WatchGuruAPI

/// Whether this copy of the app is still served (#327).
///
/// At launch and whenever the app comes back to the front (at most once an
/// hour) it reads `GET /api/v1/app-config`. Below the minimum version the app
/// shows only ``UpdateRequiredView``; below the recommended one it suggests an
/// update once per recommended version. Any failure to read the answer
/// (offline, server down) leaves the app as it is: it never locks anyone out
/// on a guess.
@Observable
@MainActor
final class AppUpdate {

    enum Need: Equatable {
        case none
        case recommended(version: String, storeURL: URL)
        case required(storeURL: URL)
    }

    private(set) var need: Need = .none

    /// The App Store page the backend names, once it does. Help & feedback's
    /// "Rate Watch Guru" (#328) shows only with one: the search fallback has
    /// no review page.
    private(set) var storeURL: URL?

    /// Where the suggestion's Update button goes, while one is showing.
    var recommendedStoreURL: URL? {
        if case .recommended(_, let storeURL) = need { storeURL } else { nil }
    }

    /// Whether the backend has switched ads on (#214): off until Watch Guru
    /// has 100 monthly active accounts. Kept from the last answer, so a
    /// launch without network keeps the previous state; off before any.
    private(set) var adsEnabled = UserDefaults.standard.bool(forKey: adsKey)
    static let adsKey = "adsEnabled"

    /// Whether the backend can finish an email sign-up (#213): it mails the
    /// codes. Until it says so the welcome hides "Continue with email", so
    /// nobody waits for a code that never comes, or meets an older backend
    /// without the endpoints. Kept like ``adsEnabled``.
    private(set) var emailSignIn = UserDefaults.standard.bool(forKey: emailSignInKey)
    static let emailSignInKey = "emailSignInAvailable"

    /// The recommended version the user said "Not now" to.
    static let dismissedKey = "updateDismissedVersion"
    private static let interval: TimeInterval = 60 * 60

    private let sessions: SessionClient
    /// Nil if the bundle has no version, in which case nothing is ever
    /// decided: the app must not block on a guess.
    private let currentVersion: String?
    private var lastCheck: Date?
    private var checking = false

    init(
        sessions: SessionClient,
        currentVersion: String? = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String // not copy
    ) {
        self.sessions = sessions
        self.currentVersion = currentVersion
    }

    /// Reads the versions again, unless that worked in the last hour. A
    /// failed read is tried again at the next return to the app.
    func checkIfDue() async {
        guard let currentVersion, !checking else { return }
        if let lastCheck, Date.now.timeIntervalSince(lastCheck) < Self.interval { return }
        checking = true
        defer { checking = false }
        guard let config = await sessions.appConfig() else { return }
        lastCheck = .now
        storeURL = config.ios.storeUrl.flatMap(URL.init(string:))
        adsEnabled = config.ads ?? false
        UserDefaults.standard.set(adsEnabled, forKey: Self.adsKey)
        emailSignIn = config.emailSignIn ?? false
        UserDefaults.standard.set(emailSignIn, forKey: Self.emailSignInKey)
        need = Self.need(
            for: config.ios,
            current: currentVersion,
            dismissed: UserDefaults.standard.string(forKey: Self.dismissedKey)
        )
    }

    /// "Not now" on the suggestion: not asked again until a newer version is
    /// recommended.
    func dismissRecommendation() {
        if case .recommended(let version, _) = need {
            UserDefaults.standard.set(version, forKey: Self.dismissedKey)
        }
        need = .none
    }

    /// The decision, apart from the network, so it can be tested.
    nonisolated static func need(for versions: AppVersionResponse, current: String, dismissed: String?) -> Need {
        let store = versions.storeUrl.flatMap(URL.init(string:)) ?? fallbackStoreURL
        if let minimum = versions.minimumVersion, AppVersion.isOlder(current, than: minimum) {
            return .required(storeURL: store)
        }
        if let recommended = versions.recommendedVersion,
           AppVersion.isOlder(current, than: recommended),
           dismissed.map({ AppVersion.isOlder($0, than: recommended) }) ?? true {
            return .recommended(version: recommended, storeURL: store)
        }
        return .none
    }

    /// Until the backend names the App Store page: the App Store's search for
    /// the app, which lands on it in one tap.
    nonisolated static let fallbackStoreURL = URL(
        string: "itms-apps://search.itunes.apple.com/WebObjects/MZSearch.woa/wa/search?media=software&term=Watch%20Guru" // not copy
    )!
}

/// Version numbers as `MAJOR[.MINOR[.PATCH]]`, compared number by number, so
/// 1.10 is newer than 1.9 and 1.2 equals 1.2.0.
enum AppVersion {

    static func isOlder(_ version: String, than other: String) -> Bool {
        let a = parts(version), b = parts(other)
        for i in 0..<max(a.count, b.count) {
            let x = i < a.count ? a[i] : 0
            let y = i < b.count ? b[i] : 0
            if x != y { return x < y }
        }
        return false
    }

    /// Anything after the numbers (a build suffix) is ignored.
    private static func parts(_ version: String) -> [Int] {
        version.split(separator: ".").map { part in
            Int(part.prefix { $0.isNumber }) ?? 0
        }
    }
}
