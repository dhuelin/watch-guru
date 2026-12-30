import SwiftUI
import UIKit
import UserNotifications

/// This install's APNs token, and whether the user has agreed to see anything.
///
/// Two separate things that look like one from the outside: iOS can grant
/// permission while APNs has issued no token, and it can issue a token the user
/// has told the system to show silently. The settings screen needs both to say
/// anything true, so both live here.
///
/// A singleton, which the rest of this app avoids, because the token does not
/// arrive through anything that can be injected: it comes back on the app
/// delegate, which UIKit constructs. One shared box is the smallest honest way
/// to get it from there to a view.
@MainActor
@Observable
final class PushTokens: PushSource {

    static let shared = PushTokens()

    /// The token APNs issued, hex-encoded as the backend expects it.
    ///
    /// Nil is an ordinary answer, not an error: a simulator without a push
    /// capability, a build whose provisioning profile lacks Push Notifications
    /// (#30), and a registration that simply has not come back yet all read the
    /// same to every caller — nothing to register.
    private(set) var token: String?

    /// Why there is no token, when the system bothered to say.
    ///
    /// Kept only to be shown: a user whose notifications do not work is owed
    /// more than a switch that silently does nothing.
    private(set) var failure: String?

    /// Called each time APNs answers with a token, so one that arrives after
    /// the permission prompt reaches the server at once rather than on the
    /// next launch. Session sets it to register the device.
    @ObservationIgnored var onNewToken: (@MainActor (String) async -> Void)?

    /// Called when the user has answered the system prompt, whichever screen
    /// asked. Session sets it to register the device after a yes.
    @ObservationIgnored var onAnswer: (@MainActor (Bool) -> Void)?

    private init() {}

    /// What iOS says about notifications for this app, in the three answers
    /// that change what a screen should do.
    enum Permission: Sendable {
        /// Allowed (provisional and ephemeral count: they deliver).
        case allowed
        /// Never asked: asking shows the system prompt.
        case notAsked
        /// Refused, or turned off in Settings: only the Settings app can change it.
        case denied
    }

    func permission() async -> Permission {
        await withCheckedContinuation { continuation in
            UNUserNotificationCenter.current().getNotificationSettings { settings in
                let answer: Permission = switch settings.authorizationStatus {
                case .notDetermined: .notAsked
                case .denied: .denied
                default: .allowed
                }
                continuation.resume(returning: answer)
            }
        }
    }

    /// Whether the user has agreed to be notified at all.
    ///
    /// Asked rather than remembered, because it changes outside the app: the
    /// Settings app can revoke it while Watch Guru is in the background, and a
    /// cached answer would have this screen confidently contradict the system.
    func authorized() async -> Bool {
        // The same answer as the bell's, so a phone the bell calls allowed
        // also gets a token (provisional permission delivers too).
        await permission() == .allowed
    }

    /// Asks, once. ``onAnswer`` registers the phone if the answer is yes.
    ///
    /// iOS only ever shows this prompt once per install; afterwards the call
    /// returns the previous answer without showing anything, which is why the
    /// screen sends anyone who said no to the Settings app rather than asking
    /// again and appearing to do nothing.
    @discardableResult
    func requestAuthorization() async -> Bool {
        let granted = (try? await UNUserNotificationCenter.current()
            .requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        onAnswer?(granted)
        return granted
    }

    /// Asks APNs for a token. The answer arrives on the app delegate.
    func registerWithAPNs() {
        // Said about an earlier attempt.
        failure = nil
        UIApplication.shared.registerForRemoteNotifications()
    }

    /// Nothing more is delivered here, and what was shown is gone. On the
    /// phone itself, so it needs no network.
    func stop() {
        token = nil
        UIApplication.shared.unregisterForRemoteNotifications()
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
    }

    fileprivate func received(_ token: String) {
        self.token = token
        self.failure = nil
        if let onNewToken { Task { await onNewToken(token) } }
    }

    fileprivate func failed(_ message: String) {
        self.token = nil
        self.failure = message
    }
}

/// The only reason this app has an app delegate.
///
/// A device token cannot be awaited: UIKit hands it back through these two
/// methods and nowhere else, so SwiftUI needs an adaptor to receive it. It is
/// also the notification centre's delegate, which has to be set before launch
/// finishes for a tap that launched the app to be delivered (#225).
final class PushDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    /// A notification that arrives while the app is open still shows, as a
    /// banner: a new episode is news whichever screen is up.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    /// A tapped notification opens what it is about. The server puts a
    /// `watchguru://titles/{id}/episodes/{id}` link under "deepLink"
    /// (PushMessage on the backend).
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let link = response.notification.request.content.userInfo["deepLink"] as? String
        guard let link, let url = URL(string: link) else {
            UsageAnalytics.log(.notificationOpened(.other))
            return
        }
        UsageAnalytics.log(.notificationOpened(url.pathComponents.contains("episodes") ? .newEpisode : .other))
        await MainActor.run { _ = DeepLinks.shared.open(url) }
    }

    func application(
        _ application: UIApplication,
        didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data
    ) {
        // Hex, because that is what the backend stores and what every push
        // service expects. `deviceToken.description` looks similar and has not
        // been that since iOS 13.
        let hex = deviceToken.map { String(format: "%02x", $0) }.joined()
        Task { @MainActor in PushTokens.shared.received(hex) }
    }

    func application(
        _ application: UIApplication,
        didFailToRegisterForRemoteNotificationsWithError error: Error
    ) {
        // Routine in development: a simulator, or a profile without the Push
        // Notifications capability, fails here every launch. Recorded rather
        // than logged so the settings screen can say what happened.
        let message = error.localizedDescription
        Task { @MainActor in PushTokens.shared.failed(message) }
    }
}
