import XCTest

/// Takes the App Store screenshots: signs in to the demo account and saves one
/// picture per screen. Not a test of anything, and in no CI run: it is started
/// by `tools/store-shots/capture-ios.sh`, which says what it needs.
///
/// Buttons are found by their text, looked up in the app's own catalogue, so it
/// works in every language the app ships.
final class StoreShots: XCTestCase {
    private var app: XCUIApplication!
    private var words: Bundle!
    private var folder: URL!

    private static func environment(_ name: String) -> String {
        ProcessInfo.processInfo.environment[name] ?? ""
    }

    override func setUpWithError() throws {
        continueAfterFailure = true
        let language = Self.environment("SHOTS_LANGUAGE")
        folder = URL(filePath: Self.environment("SHOTS_FOLDER"))
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let path = try XCTUnwrap(
            Bundle(for: Self.self).path(forResource: language, ofType: "lproj"),
            "no texts for \(language)"
        )
        words = Bundle(path: path)

        app = XCUIApplication()
        app.launchArguments = [
            "-AppleLanguages", "(\(language))",
            "-AppleLocale", Self.environment("SHOTS_LOCALE"),
        ]
        XCUIDevice.shared.orientation = .portrait
    }

    @MainActor
    func testTakeStoreShots() throws {
        app.launch()
        try signInIfNeeded()

        // 1: Up Next, without last month's card, which covers it in the first
        // week of a month.
        XCTAssert(button("Library").waitForExistence(timeout: 30), "not signed in")
        let wrap = button("Hide")
        if wrap.waitForExistence(timeout: 6) { wrap.tap() }
        // Home opens on the page it was left on, the calendar after a run.
        let first = button("Up Next")
        if first.waitForExistence(timeout: 5), first.isHittable { first.tap() }
        // An iPad shows a title beside the list. Not the one picture 2 shows.
        if wide { row("Moth Hour,") }
        shoot("1-up-next")

        // 2 and 3: a series, then where it streams.
        open("watchguru://titles/\(Self.environment("SHOTS_TITLE"))")
        shoot("2-title")
        reach(app.staticTexts[word("Where to watch")], top: 0.18)
        shoot("3-where-to-watch")

        // 4: the calendar.
        open("watchguru://coming-up")
        let layout = button("Show as")
        if layout.waitForExistence(timeout: 10) {
            layout.tap()
            let month = button("Month")
            if month.waitForExistence(timeout: 5) { month.tap() }
        }
        // The first day with something on it: today may have nothing.
        let day = app.buttons.matching(NSPredicate(format: "value == %@", word("New episodes"))).firstMatch
        if day.waitForExistence(timeout: 5) { day.tap() }
        if wide { row("The Ninth Meridian,") }
        shoot("4-coming-up")

        // 5: statistics.
        tab("Profile")
        // The strip of figures opens them: one button, read as one text.
        let strip = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", word("Day streak"))).firstMatch
        XCTAssert(strip.waitForExistence(timeout: 10), "no figures on the profile")
        strip.tap()
        shoot("5-statistics")

        // 6 and 7: the library, and one of its lists.
        tab("Library")
        shoot("6-library")
        press("Lists")
        row("Rainy Sundays")
        shoot("7-lists")

        // 8: what friends have been watching.
        tab("Friends")
        reach(app.staticTexts[word("From people you follow")])
        shoot("8-friends")
    }

    @MainActor
    private func signInIfNeeded() throws {
        let email = button("Continue with email")
        guard email.waitForExistence(timeout: 12) else { return }
        email.tap()
        let address = app.textFields.firstMatch
        XCTAssert(address.waitForExistence(timeout: 10))
        address.tap()
        address.typeText(Self.environment("SHOTS_EMAIL"))
        let password = app.secureTextFields.firstMatch
        password.tap()
        password.typeText(Self.environment("SHOTS_PASSWORD") + "\n")
        // iOS offers to save the password, in its own language.
        let system = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for name in ["Not Now", word("Not now")] {
            for owner in [app!, system] where owner.buttons[name].waitForExistence(timeout: 3) {
                owner.buttons[name].tap()
                return
            }
        }
    }

    private func word(_ key: String) -> String {
        words.localizedString(forKey: key, value: key, table: nil)
    }

    @MainActor
    private func button(_ key: String) -> XCUIElement {
        app.buttons[word(key)].firstMatch
    }

    /// Changes tab. iOS keeps a second, empty copy of the tab bar that comes
    /// first and cannot be tapped, and a scrolled page folds the bar away.
    @MainActor
    private func tab(_ key: String) {
        let all = app.buttons.matching(NSPredicate(format: "label == %@", word(key)))
        for _ in 0..<6 {
            if let shown = all.allElementsBoundByIndex.last(where: { $0.frame.height > 1 && $0.isHittable }) {
                shown.tap()
                return
            }
            app.swipeDown()
        }
        XCTFail("no tab \(key)")
    }

    @MainActor
    private func open(_ link: String) {
        app.open(URL(string: link)!)
        settle()
    }

    private var wide: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    /// Taps the row of something from the demo account, whose names are the
    /// same in every language.
    @MainActor
    private func row(_ name: String) {
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        XCTAssert(row.waitForExistence(timeout: 10), "no row \(name)")
        settle() // a tap while the page still slides in only marks the row
        row.tap()
    }

    /// Taps a row that may be further down.
    @MainActor
    private func press(_ key: String) {
        let row = button(key)
        XCTAssert(row.waitForExistence(timeout: 10), "no \(key)")
        for _ in 0..<5 where !row.isHittable { app.swipeUp(velocity: .slow) }
        row.tap()
    }

    /// Scrolls until something stands in the upper part of the screen.
    @MainActor
    private func reach(_ element: XCUIElement, top: CGFloat = 0.3) {
        let height = app.frame.height
        for _ in 0..<12 {
            guard !element.exists || element.frame.minY > height * top else { return }
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.7))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.5))
            from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.2)
        }
    }

    /// Pictures load from this machine, so a short wait is enough.
    @MainActor
    private func settle() {
        _ = app.wait(for: .runningForeground, timeout: 10)
        Thread.sleep(forTimeInterval: 2.5)
    }

    @MainActor
    private func shoot(_ name: String) {
        settle()
        do {
            try XCUIScreen.main.screenshot().pngRepresentation
                .write(to: folder.appending(path: "\(name).png"))
            // To find out why a picture shows something else.
            try app.debugDescription.write(
                to: folder.appending(path: "\(name).txt"), atomically: true, encoding: .utf8)
        } catch {
            XCTFail("\(name): \(error)")
        }
    }
}
