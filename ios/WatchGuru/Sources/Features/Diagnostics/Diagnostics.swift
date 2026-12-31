import Foundation
import WatchGuruAPI
import UIKit
import UserNotifications

/// What the Diagnostics screen (#323) knows about this install, and the plain
/// text report built from it for support.
///
/// Read-only and local: it shows the user's own account id and nothing else
/// about them, never a token, and the report is only sent if they send it.
enum Diagnostics {

    static let supportAddress = "support@moonwiselabs.com" // not copy

    /// The report's fixed words. English on purpose: it is read by support,
    /// not shown as copy.
    enum English {
        static let appName = "Watch Guru" // not copy
        static let reportTitle = "Watch Guru diagnostics" // not copy
        static let recentRequests = "Recent requests (newest first)" // not copy
        static let noAnswer = "no answer" // not copy
        static let noSyncYet = "no sync yet" // not copy
        static let milliseconds = "ms" // not copy
        static let simulator = " (Simulator)" // not copy
        static let newline = "\n"
        /// Marks a mail that reports content (docs/MODERATION.md).
        static let reportedList = "Reported list:" // not copy
        static let debug = "Debug" // not copy
        static let testFlight = "TestFlight" // not copy
        static let appStore = "App Store" // not copy
        static let shortVersionKey = "CFBundleShortVersionString" // not copy
        static let buildKey = "CFBundleVersion" // not copy
        static let simulatorModelKey = "SIMULATOR_MODEL_IDENTIFIER" // not copy
    }

    /// Where this build came from. Decides whether Diagnostics is always in
    /// Settings (debug, TestFlight) or unlocked by tapping the version.
    enum Channel: Sendable {
        case debug, testFlight, appStore

        static let current: Channel = {
            #if DEBUG
            return .debug
            #else
            // TestFlight installs carry a sandbox receipt; App Store ones a
            // production receipt. Read synchronously and without StoreKit,
            // which may ask the user to sign in to answer.
            return Bundle.main.appStoreReceiptURL?.lastPathComponent == "sandboxReceipt" ? .testFlight : .appStore // not copy
            #endif
        }()

        var name: String {
            switch self {
            case .debug: English.debug
            case .testFlight: English.testFlight
            case .appStore: English.appStore
            }
        }
    }

    /// The key that keeps Diagnostics in Settings once unlocked.
    static let unlockedKey = "diagnostics.unlocked"
    /// Taps on the version row that unlock it, as Android's developer options.
    static let tapsToUnlock = 7

    static var alwaysAvailable: Bool { Channel.current != .appStore }

    static var appVersion: String {
        Bundle.main.object(forInfoDictionaryKey: English.shortVersionKey) as? String ?? "?"
    }

    static var buildNumber: String {
        Bundle.main.object(forInfoDictionaryKey: English.buildKey) as? String ?? "?"
    }

    /// "1.2.0 (45)".
    static var versionAndBuild: String { "\(appVersion) (\(buildNumber))" }

    /// The hardware model, such as "iPhone17,1", which says more than
    /// "iPhone" when a bug is limited to one device.
    static var deviceModel: String {
        #if targetEnvironment(simulator)
        if let model = ProcessInfo.processInfo.environment[English.simulatorModelKey] {
            return model + English.simulator
        }
        #endif
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { raw in
            String(decoding: raw.prefix { $0 != 0 }, as: UTF8.self)
        }
    }

    @MainActor
    static var systemVersion: String {
        "\(UIDevice.current.systemName) \(UIDevice.current.systemVersion)"
    }

    /// One line of the screen and of the report.
    struct Row: Identifiable, Sendable {
        let id = UUID()
        let title: LocalizedStringResource
        let value: Value

        enum Value: Sendable {
            /// Shown as it is: versions, ids, times, codes.
            case text(String)
            /// A word that is translated on screen and English in the report.
            case word(LocalizedStringResource)
        }

        init(_ title: LocalizedStringResource, _ value: String) {
            self.title = title
            self.value = .text(value)
        }

        init(_ title: LocalizedStringResource, word: LocalizedStringResource) {
            self.title = title
            self.value = .word(word)
        }

        init(_ title: LocalizedStringResource, _ flag: Bool) {
            self.init(title, word: flag ? "Yes" : "No")
        }

        var displayValue: String {
            switch value {
            case .text(let text): text
            case .word(let word): String(localized: word)
            }
        }

        var reportLine: String {
            let value = switch value {
            case .text(let text): text
            case .word(let word): Diagnostics.english(word)
            }
            return "\(Diagnostics.english(title)): \(value)"
        }
    }

    struct Group: Identifiable, Sendable {
        let id = UUID()
        let title: LocalizedStringResource
        let rows: [Row]
    }

    /// A resource in English whatever the app's language: support reads one
    /// language.
    static func english(_ resource: LocalizedStringResource) -> String {
        var english = resource
        english.locale = Locale(identifier: "en") // not copy
        return String(localized: english)
    }

    /// The report as plain text: groups, then the recent requests.
    static func report(groups: [Group], requests: [APILog.Entry], now: Date = .now) -> String {
        var lines = ["\(English.reportTitle), \(timestamp(now))"]
        for group in groups {
            lines.append("")
            lines.append("## \(english(group.title))") // not copy
            lines += group.rows.map(\.reportLine)
        }
        lines.append("")
        lines.append("## \(English.recentRequests)")
        if requests.isEmpty { lines.append("none") } // not copy
        lines += requests.map(requestLine)
        return lines.joined(separator: "\n")
    }

    static func requestLine(_ entry: APILog.Entry) -> String {
        let status = entry.status.map(String.init) ?? English.noAnswer
        return "\(time(entry.date)) \(entry.method) \(entry.path) \(status) \(duration(entry.milliseconds))"
    }

    /// "120 ms": a unit symbol, the same in every language.
    static func duration(_ milliseconds: Int) -> String {
        "\(milliseconds) \(English.milliseconds)"
    }

    /// ISO 8601 in UTC, the time the server's logs use.
    static func timestamp(_ date: Date) -> String {
        date.formatted(.iso8601)
    }

    /// The time of day in UTC, as in the server's logs.
    static func time(_ date: Date) -> String {
        String(timestamp(date).dropFirst(11).prefix(8))
    }

    /// A mailto: link to support. Every character outside the unreserved set
    /// is encoded, so a report with `&` or `=` arrives whole.
    static func mail(subject: String, body: String) -> URL? {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        func encode(_ text: String) -> String {
            text.addingPercentEncoding(withAllowedCharacters: allowed) ?? ""
        }
        return URL(string: "mailto:\(supportAddress)?subject=\(encode(subject))&body=\(encode(body))") // not copy
    }

    /// The short block at the end of every support mail: enough to start
    /// without asking, and nothing about the person.
    @MainActor
    static var mailFooter: String {
        [
            "--",
            "\(English.appName) \(versionAndBuild), \(Channel.current.name)",
            "\(systemVersion), \(deviceModel)",
        ].joined(separator: English.newline)
    }
}

extension Diagnostics {

    /// Whether the server answers its health check, and how fast.
    static func ping(_ base: URL) async -> (Bool, Int) {
        let request = URLRequest(
            url: base.appending(path: "actuator/health"), // not copy
            cachePolicy: .reloadIgnoringLocalCacheData,
            timeoutInterval: 10
        )
        let start = Date()
        let response = try? await URLSession.shared.data(for: request).1
        let milliseconds = Int(Date().timeIntervalSince(start) * 1000)
        return ((response as? HTTPURLResponse)?.statusCode == 200, milliseconds)
    }

    /// "partial 2026-12-22T10:00:00Z, 12/0/3": the last sync's outcome and
    /// its imported, skipped and failed counts. Never its error message,
    /// which names titles and servers.
    static func lastRun(_ runs: [WatchGuruAPI.SyncRunResponse]) -> String {
        guard let run = runs.max(by: { $0.startedAt < $1.startedAt }) else { return English.noSyncYet }
        let counts = "\(run.itemsImported)/\(run.itemsSkipped)/\(run.itemsFailed)"
        return "\(run.status.rawValue.lowercased()) \(timestamp(run.finishedAt ?? run.startedAt)), \(counts)"
    }

    /// Tips, the rating prompt and dismissed notices start over, as on a new
    /// install. TipKit can only reset its store before it is configured, so
    /// that part happens on the next launch (``GestureTips/configure()``).
    static func resetTipsAndPrompts() {
        let defaults = UserDefaults.standard
        let prefixes = ["reviewPrompt.", "gestureTip", "notificationAsk.", "updateDismissedVersion", "home.wrapDismissed"] // not copy
        for key in defaults.dictionaryRepresentation().keys where prefixes.contains(where: key.hasPrefix) {
            defaults.removeObject(forKey: key)
        }
        WidgetMarkCount().clear()
        defaults.set(true, forKey: resetTipsKey)
    }

    static let resetTipsKey = "diagnostics.resetTipsOnLaunch"
}
