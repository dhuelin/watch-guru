import FirebaseCore
import FirebaseCrashlytics
import Foundation

/// Crash reports through Firebase Crashlytics (#326, docs/ANALYTICS.md
/// "Crash reports").
///
/// Unlike Analytics, crash reports do not wait for the ad consent: a report
/// carries the crash, the app version, the device model and OS, never an
/// account, a title or anything typed. They are on by default and the
/// Settings switch "Share crash reports" turns them off; turning it off also
/// deletes any report not yet sent.
///
/// Collection starts off in the Info.plist (FirebaseCrashlyticsCollectionEnabled)
/// and `apply()` turns it on from the stored choice right after Firebase
/// starts. Like Analytics, nothing happens in Debug builds or without a
/// GoogleService-Info.plist.
enum CrashReporting {

    /// The UserDefaults key behind the Settings switch.
    static let enabledKey = "crashReportsEnabled"

    static var isEnabled: Bool {
        UserDefaults.standard.object(forKey: enabledKey) as? Bool ?? true
    }

    /// Applies the stored choice. Called once Firebase has started, and again
    /// whenever the Settings switch changes.
    static func apply() {
        guard FirebaseApp.app() != nil else { return }
        let enabled = isEnabled
        Crashlytics.crashlytics().setCrashlyticsCollectionEnabled(enabled)
        if !enabled { Crashlytics.crashlytics().deleteUnsentReports() }
    }

    /// Records a failure that did not crash the app but should never happen,
    /// such as a server error or a response the app could not read. Only the
    /// error's type and code go out, never a message that could hold user data.
    ///
    /// - Parameter count: how many, for a failure that is about a number of
    ///   things. It goes out as a value beside the report and not as its
    ///   code, so that reports with different counts stay one entry.
    static func recordNonFatal(_ domain: String, code: Int, count: Int? = nil) {
        guard FirebaseApp.app() != nil, isEnabled else { return }
        var values: [String: Any] = [:]
        if let count { values["count"] = count } // not copy
        Crashlytics.crashlytics().record(error: NSError(domain: domain, code: code, userInfo: values))
    }
}
