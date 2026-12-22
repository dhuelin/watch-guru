import Foundation
import Testing
@testable import WatchGuru

/// The String Catalog (#270) compiles into every language, plural forms
/// included: a catalogue that built but shipped no German would fall back to
/// English with nothing to say so.
struct StringCatalogTests {

    /// The app's compiled strings for one language.
    private func bundle(_ language: String) throws -> Bundle {
        // The host app: unit tests run inside it.
        let app = Bundle.main
        let path = try #require(app.path(forResource: language, ofType: "lproj"), "no \(language).lproj in the app")
        return try #require(Bundle(path: path))
    }

    @Test(arguments: ["de", "es", "fr", "pt-BR"])
    func everyLanguageShips(_ language: String) throws {
        let translated = String(localized: "Up Next", bundle: try bundle(language))
        #expect(translated != "Up Next")
    }

    @Test func pluralsPickTheirForm() throws {
        let german = try bundle("de")
        #expect(String(localized: "\(1) episodes", bundle: german) == "1 Folge")
        #expect(String(localized: "\(3) episodes", bundle: german) == "3 Folgen")
        let english = try bundle("en")
        #expect(String(localized: "\(1) titles", bundle: english) == "1 title")
    }

    @Test func aSubstitutionCountsItsOwnArgument() throws {
        let english = try bundle("en")
        #expect(String(localized: "Rated \("4.5") of 5 by \(1) players", bundle: english) == "Rated 4.5 of 5 by 1 player")
        #expect(String(localized: "\("Anna") and \(1) others watched this", bundle: english) == "Anna and 1 other watched this")
    }

    @Test func aWholeSentenceVariesWhereItsWordsAgree() throws {
        // Spanish, French and Portuguese agree the participle with the count,
        // so the whole sentence, other argument included, is the plural.
        let french = try bundle("fr")
        #expect(String(localized: "Marked \(1) episodes of \("Dark") watched", bundle: french)
            == "1 épisode de Dark marqué comme vu")
        #expect(String(localized: "Marked \(3) episodes of \("Dark") watched", bundle: french)
            == "3 épisodes de Dark marqués comme vus")
    }
}
