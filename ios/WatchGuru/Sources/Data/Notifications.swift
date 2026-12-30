import Foundation
import Observation
import WatchGuruAPI

extension NotificationSettingsResponse {
    /// Whether the backend can reach iPhones at all; an older one does not say.
    var reachesIPhone: Bool { reachable?.contains(.ios) ?? false }
}

/// What ``Notifications`` needs of iOS: ``PushTokens`` in the app, a stand-in
/// in tests.
@MainActor
protocol PushSource: AnyObject {
    func permission() async -> PushTokens.Permission
    /// Asks, once ever. A yes comes back through ``Notifications/answered(_:)``.
    @discardableResult
    func requestAuthorization() async -> Bool
    /// Asks APNs for an address, which arrives in ``Notifications/received(_:)``.
    func registerWithAPNs()
    func stop()
}

/// Keeps the backend in line with this phone, and knows whether notifications
/// are worth offering (#422).
///
/// Registered while iOS allows notifications and they are on for the account,
/// forgotten otherwise (docs/PRIVACY.md promises as much). The same rules as
/// Android's `DeviceRegistrar` and `NotificationAskViewModel`.
///
/// Registering and forgetting overlap easily: a switch moved twice, a sign-out
/// during a launch. So the backend is told one thing at a time (``inTurn``),
/// and an answer from before a switch moved or a session ended changes nothing
/// (``round``).
@Observable
@MainActor
final class Notifications {

    /// How far registering this phone has come, for the settings screen.
    enum Registration: Equatable {
        /// Not wanted, or not yet begun.
        case idle
        case underWay
        case done
        case failed
    }

    /// Whether the backend can reach iPhones, as it last said. Until then no
    /// screen offers a switch that could never do anything.
    private(set) var isReachable: Bool

    /// Whether to show the card that explains notifications before iOS asks.
    private(set) var isOffered = false

    private(set) var registration = Registration.idle

    /// The address the backend holds for this phone, or may hold. Kept, so
    /// that it can be taken back on a later launch, when APNs has issued none.
    @ObservationIgnored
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
    @ObservationIgnored private let push: any PushSource
    @ObservationIgnored private let defaults: UserDefaults

    /// Whether an address from APNs is to go to the backend.
    @ObservationIgnored private var isWanted = false
    /// Goes up when a switch moves or a session ends.
    @ObservationIgnored private var round = 0
    /// The last thing the backend was told, or is being told.
    @ObservationIgnored private var lastTurn: Task<Void, Never>?
    /// Ends the wait for an address that does not come.
    @ObservationIgnored private var limit: Task<Void, Never>?
    /// What iOS said when the backend was last brought in line.
    @ObservationIgnored private var lastPermission: PushTokens.Permission?

    init(client: WatchGuruClient, push: any PushSource = PushTokens.shared, defaults: UserDefaults = .standard) {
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
        let round = round
        guard let settings = try? await client.notificationSettings() else { return }
        let permission = await push.permission()
        guard round == self.round else { return }
        learned(settings)
        isOffered = Self.offers(settings, permission: permission, closed: defaults.bool(forKey: Key.closed))
    }

    /// Finds out whether the backend can reach iPhones, for Settings.
    func refreshReachable() async {
        guard let settings = try? await client.notificationSettings() else { return }
        learned(settings)
    }

    /// The card's "Turn on notifications": iOS asks, once ever.
    func allow() async {
        close()
        await push.requestAuthorization()
    }

    /// The user has answered iOS, on whichever screen it asked.
    func answered(_ granted: Bool) {
        isOffered = false
        lastPermission = granted ? .allowed : .denied
        if granted { register() }
    }

    /// "Not now". One no is enough; a series' bell and Settings have the way back.
    func close() {
        defaults.set(true, forKey: Key.closed)
        isOffered = false
    }

    /// Every launch with a session, and after a sign-in. APNs reissues tokens
    /// without saying so, hence every time.
    func bringInLine() async {
        let round = round
        let permission = await push.permission()
        guard round == self.round else { return }
        lastPermission = permission
        guard permission == .allowed else {
            await forget()
            return
        }
        if registration != .done { registration = .underWay }
        guard let settings = try? await client.notificationSettings() else {
            if round == self.round, registration != .done { registration = .failed }
            return
        }
        guard round == self.round else { return }
        await apply(settings)
    }

    /// Back in front, perhaps from the Settings app. Only if iOS says
    /// something new, or the last attempt came to nothing.
    func cameBack() async {
        // Nil until the launch has asked, and while nobody is signed in.
        guard let lastPermission else { return }
        let permission = await push.permission()
        let unfinished = permission == .allowed ? registration == .failed : registeredToken != nil
        guard permission != lastPermission || unfinished, self.lastPermission != nil else { return }
        await bringInLine()
    }

    /// The account's switch has moved, and this is the server's answer.
    func changed(_ settings: NotificationSettingsResponse) async {
        round += 1
        await apply(settings)
    }

    private func apply(_ settings: NotificationSettingsResponse) async {
        learned(settings)
        guard settings.enabled else {
            await forget()
            return
        }
        // Nothing would ever be sent, so there is no address to ask for.
        guard settings.reachesIPhone else {
            registration = .idle
            return
        }
        if registration != .done { registration = .underWay }
        let round = round
        let permission = await push.permission()
        guard round == self.round else { return }
        guard permission == .allowed else {
            registration = .idle
            return
        }
        register()
    }

    private func register() {
        isWanted = true
        registration = .underWay
        push.registerWithAPNs()
        limit?.cancel()
        limit = Task { [weak self] in
            guard (try? await Task.sleep(for: .seconds(15))) != nil, let self else { return }
            if registration == .underWay { registration = .failed }
        }
    }

    /// An address from APNs: the backend hears of it now.
    func received(_ token: String) async {
        guard isWanted else { return }
        let round = round
        await inTurn { [self] in
            guard round == self.round else { return }
            let before = registeredToken
            // Kept before it is sent: an answer that is lost must not leave the
            // backend with an address this phone has forgotten.
            registeredToken = token
            let told = await devices.register(token: token)
            if round == self.round { registration = told ? .done : .failed }
            // The old address is this same phone.
            if told, let before, before != token { await devices.unregister(token: before) }
        }
    }

    /// The end of a session, at once and without a network: nothing more
    /// arrives here, and what was shown is gone. The phone may be somebody
    /// else's next.
    func silence() {
        isOffered = false
        lastPermission = nil
        stopRegistering()
        push.stop()
    }

    /// Tells the backend to forget this phone. While the session still exists,
    /// since it is a call about the caller's own device.
    ///
    /// After whatever the backend is being told already: a registration that
    /// arrived last would undo this. Sign-out waits for it, so that is given
    /// up after `patience`.
    func unregister(patience: Duration = .seconds(5)) async {
        stopRegistering()
        await inTurn(patience: patience) { [self] in
            guard let token = registeredToken else { return }
            if await devices.unregister(token: token) { registeredToken = nil }
        }
    }

    private func forget() async {
        push.stop()
        await unregister()
    }

    private func stopRegistering() {
        round += 1
        isWanted = false
        limit?.cancel()
        registration = .idle
    }

    /// Does `work` once everything before it is done, or given up.
    private func inTurn(patience: Duration? = nil, _ work: @escaping @MainActor () async -> Void) async {
        let before = lastTurn
        let turn = Task { @MainActor in
            if let before {
                var clock: Task<Void, Never>?
                if let patience {
                    clock = Task {
                        if (try? await Task.sleep(for: patience)) != nil { before.cancel() }
                    }
                }
                // Given up, this gives up what it waits for as well.
                await withTaskCancellationHandler { await before.value } onCancel: { before.cancel() }
                clock?.cancel()
            }
            await work()
        }
        lastTurn = turn
        await turn.value
    }

    private func learned(_ settings: NotificationSettingsResponse) {
        isReachable = settings.reachesIPhone
        defaults.set(isReachable, forKey: Key.reachable)
    }
}
