import Foundation
import Observation
import WatchGuruAPI

/// The notification settings screen.
///
/// Two switches with different scopes — one global, one per series — and the
/// global one wins. The server enforces that; this only has to show it, which
/// is why turning the global switch off disables the list rather than hiding
/// it: somebody who turns everything off and back on should find their
/// per-series choices where they left them.
///
/// Every change is sent at once and the server's answer replaces local state.
/// No save button, and no optimistic flip either: a switch that springs back is
/// confusing, but a switch that lies is worse.
@Observable
@MainActor
final class NotificationSettingsModel {

    private let client: WatchGuruClient
    private let notifications: Notifications
    private let push: PushTokens

    var state: ViewState<NotificationSettingsResponse> = .loading
    /// Counts reads and changes: only the latest says how the switches stand.
    private var latest = 0
    var isBusy = false
    var failureMessage: String?

    /// Whether iOS will let this app show anything at all.
    ///
    /// Read from the system on each appearance rather than remembered: it can
    /// be revoked in the Settings app while Watch Guru is in the background,
    /// and a cached answer would have this screen contradict the system.
    var isAuthorized = false

    /// True once the user has been asked, so a second tap goes to Settings.
    ///
    /// iOS shows its prompt once per install. Asking again does nothing
    /// visible, which reads as a broken button.
    var hasBeenAsked = false

    init(client: WatchGuruClient, notifications: Notifications, push: PushTokens = .shared) {
        self.client = client
        self.notifications = notifications
        self.push = push
    }

    /// Why no push can arrive, if something is in the way.
    ///
    /// Three things must all be true and they fail independently: iOS has to
    /// permit notifications, APNs has to have issued a token the backend knows,
    /// and the switches have to be on. A screen showing only the switches would
    /// leave somebody toggling a setting that could never do anything.
    var obstacle: Obstacle? {
        Self.obstacle(
            enabled: state.value?.enabled ?? false,
            authorized: isAuthorized,
            token: push.token,
            registeredDevices: state.value?.registeredDevices ?? 0,
            failure: push.failure,
            isRegistering: notifications.registration == .underWay
        )
    }

    /// The same decision, as a function of its inputs.
    ///
    /// Pulled out so the ordering can be tested: `PushTokens` is a singleton
    /// the test target cannot substitute, and the order is the part worth
    /// checking. Reporting "not registered" to somebody who has not been asked
    /// for permission sends them looking in the wrong place.
    static func obstacle(
        enabled: Bool,
        authorized: Bool,
        token: String?,
        registeredDevices: Int,
        failure: String?,
        isRegistering: Bool = false
    ) -> Obstacle? {
        // Nothing is in the way of a thing the user has switched off.
        guard enabled else { return nil }
        // Most specific first, and in the order the user would have to fix
        // them: permission, then a token, then the backend knowing about it.
        if !authorized { return .notAuthorized }
        // On its way, unless iOS has already said why not.
        if isRegistering, failure == nil { return nil }
        if token == nil { return .noToken(reason: failure) }
        if registeredDevices == 0 { return .notRegistered }
        return nil
    }

    enum Obstacle: Equatable {
        /// iOS has not been asked, or was told no.
        case notAuthorized
        /// APNs issued nothing. Usual in development: see #30.
        case noToken(reason: String?)
        /// A token exists but the backend has not been told about it.
        case notRegistered
    }

    func load() async {
        latest += 1
        let mine = latest
        isAuthorized = await push.authorized()
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }
        do {
            let settings = try await client.notificationSettings()
            if mine == latest { state = .content(settings) }
        } catch {
            if mine == latest { state = .failed(error) }
        }
    }

    func setEnabled(_ enabled: Bool) async {
        await change { try await self.client.setNotificationsEnabled(enabled) }
        // On: this phone is registered. Off: the backend forgets it.
        if let settings = state.value, settings.enabled == enabled { await notifications.changed(settings) }
    }

    func setSeries(titleId: Int64, newEpisodes: Bool) async {
        await change {
            try await self.client.setSeriesNotification(titleId: titleId, newEpisodes: newEpisodes)
        }
    }

    /// Asks iOS. A yes registers with APNs, whose token goes to the backend
    /// as soon as it arrives (``Notifications/received(_:)``).
    func requestAuthorization() async {
        hasBeenAsked = true
        isAuthorized = await push.requestAuthorization()
    }

    private func change(
        _ request: @escaping () async throws -> NotificationSettingsResponse
    ) async {
        guard !isBusy else { return }
        isBusy = true
        latest += 1
        defer {
            isBusy = false
            // A read that began meanwhile may have been answered before the change.
            latest += 1
            if case .refreshing(let settings) = state { state = .content(settings) }
        }
        do {
            // The server's whole answer rather than the value just sent, so the
            // global switch and the list cannot drift apart.
            state = .content(try await request())
        } catch {
            failureMessage = String(localized: "That could not be saved. Please try again.")
        }
    }
}
