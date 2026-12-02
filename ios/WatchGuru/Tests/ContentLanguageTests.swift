import XCTest
@testable import WatchGuru

/// Which language the backend is asked for the catalogue in.
final class ContentLanguageTests: XCTestCase {

    func testTheResolvedLocalisationIsSent() {
        XCTAssertEqual(ContentLanguage.code(from: ["de"]), "de")
        XCTAssertEqual(ContentLanguage.code(from: ["en"]), "en")
    }

    func testOnlyThePrimarySubtagIsSent() {
        XCTAssertEqual(ContentLanguage.code(from: ["pt-BR"]), "pt")
        XCTAssertEqual(ContentLanguage.code(from: ["zh_Hans"]), "zh")
        XCTAssertEqual(ContentLanguage.code(from: ["DE"]), "de")
    }

    func testBaseIsNotALanguage() {
        XCTAssertEqual(ContentLanguage.code(from: ["Base", "de"]), "de")
        XCTAssertEqual(ContentLanguage.code(from: ["Base"]), "en")
    }

    func testNothingResolvedMeansEnglish() {
        XCTAssertEqual(ContentLanguage.code(from: []), "en")
    }

    func testTheAppBundleResolvesToALanguageItShips() {
        // The app ships en and de; whatever the simulator's language, the
        // answer must be one of those, never the device's own preference.
        XCTAssertTrue(["en", "de"].contains(ContentLanguage.current()))
    }
}
