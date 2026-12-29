import Foundation
import Observation
import WatchGuruAPI

extension NotificationSettingsResponse {
    /// Whether the backend can reach iPhones at all; an older one does not say.
    var reachesIPhone: Bool { reachable?.contains(.ios) ?? false }
}

/// Keeps the backend in line with this phone, and knows whether notifications
/// are worth offering (#422).
///
/// Registered while iOS allows notifications and they are on for the account,
/// forgotten otherwise (docs/PRIVACY.md promises as much). The same rules as
/// Android's `DeviceRegistrar` and `NotificationAskViewModel`.
@Observable
@MainActor
final class Notifications {

    /// Whether the backend can reach iPhones, as it last said. Until then no
    /// screen offers a switch that could never do anything.
    private(set) var isReachable: Bool

    /// Whether to show the card that explains notifications before iOS asks.
    private(set) var isOffered = false

    /// The address the backend holds for this phone. Kept, so that it can be
    /// taken back on a later launch, when APNs has issued none.
    private(set) var registeredToken: String? {
        didSet { defaults.set(registeredToken, forKey: Key.registered) }
    }

    private enum Key {
        static let reachable = "notifications.reachable"
        static let registered = "notifications.registeredToken"
        // The prefix Diagnostics clears ("Show tips and prompts again").
        static let closed = "notificationAsk.closed"
    }

    @ObservationIgnored private let client: WatchGuruClient
    @ObservationIgnored private let devices: DeviceRegistrar
    @ObservationIgnored private let push: PushTokens
    @ObservationIgnored private let defaults: UserDefaults

    init(client: WatchGuruClient, push: PushTokens = .shared, defaults: UserDefaults = .standard) {
        self.client = client
        self.devices = DeviceRegistrar(client: client)
        self.push = push
        self.defaults = defaults
        isReachable = defaults.bool(forKey: Key.reachable)
        registeredToken = defaults.string(forKey: Key.registered)
    }

    /// Whether offering makes sense: the backend can reach this phone, the
    /// account wants to hear, iOS has never asked, and nobody has said "Not now".
    nonisolated static func offers(
        _ settings: NotificationSettingsResponse,
        permission: PushTokens.Permission,
        closed: Bool
    ) -> Bool {
        settings.reachesIPhone && settings.enabled && permission == .notAsked && !closed
    }

    /// For a screen with something to be notified about. Asks the backend only
    /// while the answer can still be yes.
    func look() async {
        guard !defaults.bool(forKey: Key.closed), await push.permission() == .notAsked else {
            isOffered = false
            return
        }
        guard let settings = try? await client.notificationSettings() else { return }
        learned(settings)
        let permission = await push.permission()
        isOffered = Self.offers(settings, permission: permission, closed: defaults.bool(forKey: Key.closed))
    }

    /// Finds out whether the backend can reach iPhones, for Settings.
    func refreshReachable() async {
        guard let settings = try? await client.notificationSettings() else { return }
        learned(settings)
    }

    /// The card's "Allow notifications": iOS asks, once ever.
    func allow() async {
        close()
        await push.requestAuthorization()
    }

    /// "Not now". One no is enough; a series' bell and Settings have the way back.
    func close() {
        defaults.set(true, forKey: Key.closed)
        isOffered = false
    }

    /// Every launch with a session, after a sign-in, and when a switch has
    /// moved. APNs reissues tokens without saying so, hence every time; the
    /// token arrives in ``received(_:)``.
    func bringInLine() async {
        guard await push.permission() == .allowed else {
            await forget()
            return
        }
        guard let settings = try? await client.notificationSettings() else { return }
        await apply(settings)
    }

    /// The same, with the settings just read or changed.
    func apply(_ settings: NotificationSettingsResponse) async {
        learned(settings)
        guard settings.enabled else {
            await forget()
            return
        }
        // Nothing would ever be sent, so there is no address to ask for.
        guard settings.reachesIPhone, await push.permission() == .allowed else { return }
        push.registerWithAPNs()
    }

    /// A token from APNs: the backend hears of it now.
    func received(_ token: String) async {
        let before = registeredToken
        // Kept before it is sent: an answer that is lost must not leave the
        // backend with an address this phone has forgotten.
        registeredToken = token
        guard await devices.register(token: token) else { return }
        // The old address is this same phone.
        if let before, before != token { await devices.unregister(token: before) }
    }

    /// The end of a session, at once and without a network: nothing more
    /// arrives here, and what was shown is gone. The phone may be somebody
    /// else's next.
    func silence() {
        isOffered = false
        push.stop()
    }

    /// Tells the backend to forget this phone. While the session still exists,
    /// since it is a call about the caller's own device.
    func unregister() async {
        guard let token = registeredToken else { return }
        if await devices.unregister(token: token), registeredToken == token { registeredToken = nil }
    }

    private func forget() async {
        guard registeredToken != nil else { return }
        push.stop()
        await unregister()
    }

    private func learned(_ settings: NotificationSettingsResponse) {
        isReachable = settings.reachesIPhone
        defaults.set(isReachable, forKey: Key.reachable)
    }
}
