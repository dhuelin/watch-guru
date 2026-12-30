import SwiftUI
import Testing
import UIKit
@testable import WatchGuru

/// A link into the app (`watchguru://titles/…`, from a notification or a
/// widget) opens its title, the first one after a launch included (#562).
///
/// Home itself in a window, and the way from the system into the app: a link
/// that is lost is lost between the two or between SwiftUI's state and the
/// screens it pushes, where a test of the state alone sees nothing.
@MainActor
@Suite(.serialized, .timeLimit(.minutes(1)))
struct LinkAtLaunchTests {

    private let link = URL(string: "watchguru://titles/42")!

    @Test("a link that was there before Home was")
    func beforeHome() async throws {
        DeepLinks.shared.open(link)
        let window = try home()
        defer { close(window) }

        #expect(await pushes(1, in: window))
    }

    @Test("the first link while Home is on screen, and the next one")
    func whileHomeIsOpen() async throws {
        let window = try home()
        defer { close(window) }
        try await Task.sleep(for: .seconds(2))
        #expect(pushed(in: window) == 0)

        DeepLinks.shared.open(link)

        #expect(await pushes(1, in: window))
    }

    /// From the system to the app, as a tap on a widget arrives. The app the
    /// tests run in is signed out, so nobody takes the title away.
    @Test("the system's first link reaches the app, and the next one")
    func throughTheSystem() async throws {
        DeepLinks.shared.pendingTitleId = nil
        defer { DeepLinks.shared.pendingTitleId = nil }
        for id: Int64 in [71, 72] {
            #expect(await UIApplication.shared.open(try #require(URL(string: "watchguru://titles/\(id)"))))
            for _ in 0..<100 where DeepLinks.shared.pendingTitleId != id {
                try await Task.sleep(for: .milliseconds(100))
            }
            #expect(DeepLinks.shared.pendingTitleId == id)
        }
    }

    /// Home as the app shows it: in a tab, on a server that does not answer.
    private func home() throws -> UIWindow {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let session = Session(
            baseURL: URL(string: "https://stub.invalid")!,
            tokens: InMemoryTokenStore(tokens: Tokens(accessToken: "access", refreshToken: "refresh", expiresIn: 900)))
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(
            rootView: TabView { HomeView {}.tabItem { Text(verbatim: "Home") } }.environment(session))
        window.makeKeyAndVisible()
        return window
    }

    private func close(_ window: UIWindow) {
        window.isHidden = true
        window.rootViewController = nil
        DeepLinks.shared.pendingTitleId = nil
    }

    /// How many screens lie on top of a tab's first one.
    private func pushed(in window: UIWindow) -> Int {
        func deepest(_ controller: UIViewController?) -> Int {
            guard let controller else { return 0 }
            let own = (controller as? UINavigationController).map { $0.viewControllers.count - 1 } ?? 0
            return max(own, controller.children.map(deepest).max() ?? 0)
        }
        return deepest(window.rootViewController)
    }

    /// Whether so many screens are pushed, and still are a moment later.
    private func pushes(_ count: Int, in window: UIWindow) async -> Bool {
        for _ in 0..<100 where pushed(in: window) != count {
            try? await Task.sleep(for: .milliseconds(100))
        }
        try? await Task.sleep(for: .seconds(1))
        return pushed(in: window) == count
    }
}
