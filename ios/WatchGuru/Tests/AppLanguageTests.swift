import XCTest
@testable import WatchGuru

/// The profile's "App language" row names the language in itself.
final class AppLanguageTests: XCTestCase {

    func testEachLanguageIsNamedInItsOwnLanguage() {
        XCTAssertEqual(AppLanguage.name(for: "de"), "Deutsch")
        XCTAssertEqual(AppLanguage.name(for: "en"), "English")
    }

    func testTheNameStartsWithACapital() {
        // French and Spanish name themselves in lower case ("français",
        // "español"); a row value reads as a label, so it is capitalised.
        XCTAssertEqual(AppLanguage.name(for: "fr"), "Français")
    }

    func testTheShippedLanguageHasAName() {
        XCTAssertTrue(["English", "Deutsch"].contains(AppLanguage.displayName()))
    }
}
