import Foundation

/// The language the app's screens are in, named for a reader.
///
/// Not the device's first preference: a French phone runs this app in English
/// while there is no French, and the profile row should say what the user
/// actually sees. `ContentLanguage` already answers that question for the
/// backend; this names the answer, in that same language ("Deutsch", not
/// "German"), the way the system's own language lists do.
enum AppLanguage {

    static func displayName(bundle: Bundle = .main) -> String {
        name(for: ContentLanguage.current(bundle: bundle))
    }

    /// "Deutsch" for "de", "English" for "en", the code itself if unknown.
    static func name(for code: String) -> String {
        let own = Locale(identifier: code)
        guard let name = own.localizedString(forLanguageCode: code) else { return code }
        return name.prefix(1).uppercased(with: own) + name.dropFirst()
    }
}
