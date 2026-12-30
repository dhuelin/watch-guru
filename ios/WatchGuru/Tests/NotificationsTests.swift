import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Registering this phone and forgetting it, where the two overlap (#422).
@MainActor
struct NotificationsTests {

    /// iOS and APNs, as a test would have them. Hands out no address by itself.
    private final class Phone: PushSource {
        var allowed = PushTokens.Permission.allowed
        private(set) var asked = 0
        private(set) var stopped = 0

        func permission() async -> PushTokens.Permission { allowed }
        func requestAuthorization() async -> Bool { allowed == .allowed }
        func registerWithAPNs() { asked += 1 }
        func stop() { stopped += 1 }
    }

    private nonisolated static let register = "POST /api/v1/me/devices"
    private nonisolated static let settings = "GET /api/v1/me/notifications"
    private nonisolated static func forget(_ token: String) -> String { "DELETE /api/v1/me/devices/\(token)" }

    private let server = StubServer()
    private let phone = Phone()
    private let defaults: UserDefaults
    private let notifications: Notifications

    init() throws {
        defaults = try #require(UserDefaults(suiteName: "notifications-\(UUID().uuidString)"))
        notifications = Self.make(server, phone, defaults)
        server.answers { Self.usual($0) }
    }

    private static func make(_ server: StubServer, _ phone: Phone, _ defaults: UserDefaults) -> Notifications {
        let client = WatchGuruClient(
            baseURL: server.baseURL,
            tokens: InMemoryTokenStore(tokens: Tokens(accessToken: "access", refreshToken: "refresh", expiresIn: 900)),
            requests: StubRequests())
        return Notifications(client: client, push: phone, defaults: defaults)
    }

    private nonisolated static func answer(enabled: Bool) -> NotificationSettingsResponse {
        NotificationSettingsResponse(enabled: enabled, reachable: [.ios], registeredDevices: 0, series: [])
    }

    private nonisolated static func usual(_ request: StubServer.Request) -> StubServer.Answer {
        request.method == "GET" ? .json(answer(enabled: true)) : .done
    }

    @Test("a launch asks for an address, and the backend hears of it")
    func registers() async {
        await notifications.bringInLine()
        #expect(phone.asked == 1)
        #expect(notifications.registration == .underWay)
        await notifications.received("one")
        #expect(server.changes == [Self.register])
        #expect(notifications.registration == .done)
        #expect(notifications.registeredToken == "one")
    }

    @Test("a lost answer keeps the address, so that it can still be taken back", .timeLimit(.minutes(1)))
    func lostAnswer() async {
        await notifications.bringInLine()
        server.answers { _ in .unreachable }
        await notifications.received("one")
        #expect(notifications.registration == .failed)
        // Not on this launch either.
        await notifications.unregister()
        #expect(notifications.registeredToken == "one")

        // The next one knows it.
        server.answers { Self.usual($0) }
        let later = Self.make(server, phone, defaults)
        #expect(later.registeredToken == "one")
        await later.unregister()
        #expect(later.registeredToken == nil)
        #expect(server.changes.last == Self.forget("one"))
    }

    @Test("a new address replaces the old one")
    func newAddress() async {
        await notifications.bringInLine()
        await notifications.received("one")
        await notifications.received("two")
        #expect(server.changes == [Self.register, Self.register, Self.forget("one")])
        #expect(notifications.registeredToken == "two")
    }

    @Test("off while registering: forgotten after the registration, not before it", .timeLimit(.minutes(1)))
    func offWhileRegistering() async {
        let gate = Gate()
        server.answers { request in
            if request.line == Self.register { await gate.pass() }
            return Self.usual(request)
        }
        await notifications.bringInLine()
        async let registering: Void = notifications.received("one")
        await gate.reached()
        async let off: Void = notifications.changed(Self.answer(enabled: false))
        while phone.stopped == 0, !Task.isCancelled { await Task.yield() }
        // Long enough for a request that did not wait its turn.
        try? await Task.sleep(for: .milliseconds(50))
        #expect(server.changes == [Self.register])
        gate.open()
        await registering
        await off
        #expect(server.changes == [Self.register, Self.forget("one")])
        #expect(server.mostAtOnce == 1)
        #expect(notifications.registeredToken == nil)
        #expect(notifications.registration == .idle)
    }

    @Test("sign-out does not wait for ever for a registration", .timeLimit(.minutes(1)))
    func signOutGivesUp() async {
        let gate = Gate()
        server.answers { request in
            if request.line == Self.register { await gate.pass() }
            return Self.usual(request)
        }
        await notifications.bringInLine()
        // Two of them, one waiting for the other.
        async let first: Void = notifications.received("one")
        await gate.reached()
        async let second: Void = notifications.received("two")
        // Until the second has joined the queue: signed out before that, it
        // would not wait at all.
        try? await Task.sleep(for: .milliseconds(50))
        // Opens the gate should sign-out wait for it after all, or the run
        // would hang here.
        let rescue = Task { @MainActor in
            guard (try? await Task.sleep(for: .seconds(5))) != nil else { return false }
            gate.open()
            return true
        }
        await notifications.unregister(patience: .milliseconds(20))
        rescue.cancel()
        #expect(await rescue.value == false)
        #expect(server.changes == [Self.register, Self.forget("one")])
        gate.open()
        await first
        await second
    }

    @Test("settings answered after the session ended register nothing", .timeLimit(.minutes(1)))
    func lateSettings() async {
        let gate = Gate()
        server.answers { request in
            if request.line == Self.settings { await gate.pass() }
            return Self.usual(request)
        }
        async let launch: Void = notifications.bringInLine()
        await gate.reached()
        // From the start, so that no screen says there is no address yet.
        #expect(notifications.registration == .underWay)
        notifications.silence()
        gate.open()
        await launch
        #expect(phone.asked == 0)
        #expect(phone.stopped == 1)
    }

    @Test("an address that comes after the switch went off is not sent")
    func lateAddress() async {
        await notifications.bringInLine()
        await notifications.changed(Self.answer(enabled: false))
        await notifications.received("one")
        #expect(server.changes.isEmpty)
        #expect(phone.stopped == 1)
    }

    @Test("back from the Settings app, a new permission counts, an old one asks nothing")
    func cameBack() async {
        phone.allowed = .denied
        await notifications.cameBack()
        #expect(phone.stopped == 0)
        await notifications.bringInLine()
        phone.allowed = .allowed
        await notifications.cameBack()
        #expect(phone.asked == 1)
        await notifications.received("one")
        await notifications.cameBack()
        #expect(phone.asked == 1)
        phone.allowed = .denied
        await notifications.cameBack()
        #expect(server.changes == [Self.register, Self.forget("one")])
    }

    @Test("a yes on any screen takes the card away and registers")
    func answered() async {
        phone.allowed = .notAsked
        await notifications.look()
        #expect(notifications.isOffered)
        notifications.answered(true)
        #expect(!notifications.isOffered)
        #expect(phone.asked == 1)
    }
}
