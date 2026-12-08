import Foundation

/// The language to ask the backend for the catalogue's text in.
///
/// Titles, plot summaries and episode names come from the server, which keeps
/// them in English and overlays a translation where one exists. Every call
/// sends this as the standard `Accept-Language`, so a German library is not
/// drawn around English episode names.
///
/// It is the language the app's *own* strings resolved to, not the device's
/// first preference. A French phone runs this app in English, since there is
/// no French, and French plot summaries inside English screens would be the
/// same mismatch the other way round. `Bundle.preferredLocalizations` has
/// already made exactly that choice — it is how the system picked the
/// `.lproj` the screens are reading. Android asks its resources the same
/// question, so the two apps cannot disagree.
enum ContentLanguage {

    static let header = "Accept-Language"

    /// Xcode's language-neutral folder, which is not a language to ask for.
    private static let baseLocalisation = "Base" // not copy

    static func current(bundle: Bundle = .main) -> String {
        code(from: bundle.preferredLocalizations)
    }

    /// The primary language subtag of the first real localisation, or "en".
    static func code(from localizations: [String]) -> String {
        guard let first = localizations.first(where: { $0 != baseLocalisation }),
              let subtag = first.split(whereSeparator: { $0 == "-" || $0 == "_" }).first,
              !subtag.isEmpty
        else { return "en" }
        return subtag.lowercased()
    }
}
