import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Posters and episode stills for the widgets, small and on disk (#281).
///
/// A widget cannot load a URL (`AsyncImage` draws nothing in WidgetKit), and
/// its process is killed, not warned, past its memory budget. So the app does
/// the fetching: it downloads each image once, shrinks it to the most pixels a
/// widget will draw, and stores a JPEG in the App Group. The widget only reads
/// a file of a few kilobytes.
///
/// Files are named after the image's own URL, so a new poster is a new file
/// and nothing goes stale; ``prune(keeping:)`` drops what no feed names.
struct WidgetArtwork: Sendable {

    /// How large an image is kept, on its longer side, in pixels.
    enum Size: Sendable {
        /// A poster: up to the medium Up Next size, about 85 by 126 pt at 3x.
        case poster
        /// The episode still behind the small and medium Up Next widget.
        case still

        var maxPixels: Int {
            switch self {
            case .poster: 400
            case .still: 900
            }
        }
    }

    let directory: URL

    init(directory: URL = WidgetSharing.offlineDirectory.appending(path: "widget-art")) {
        self.directory = directory
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    /// The file name an image URL is stored under, or nil for a URL that
    /// cannot be one of ours.
    static func name(for url: URL, size: Size) -> String? {
        let last = url.lastPathComponent
        let allowed = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_.")
        guard !last.isEmpty, last != "/", last.allSatisfy(allowed.contains) else { return nil }
        let stem = (last as NSString).deletingPathExtension
        // "2": files from before the sizes grew (#281) are not reused.
        let prefix = size == .poster ? "p2-" : "s2-" // not copy
        return prefix + stem + ".jpg" // not copy
    }

    func url(of name: String) -> URL { directory.appending(path: name) }

    /// TMDB's rendition of an image with enough pixels for `size`: the API
    /// sends stills at w300, a third of what the small widget draws.
    static func sourceURL(for url: URL, size: Size) -> URL {
        let string = url.absoluteString
        guard let range = string.range(of: #"image\.tmdb\.org/t/p/[^/]+/"#, options: .regularExpression) else {
            return url
        }
        let rendition = size == .poster ? "w500" : "w780" // not copy
        return URL(string: string.replacingCharacters(in: range, with: "image.tmdb.org/t/p/\(rendition)/")) ?? url
    }

    func exists(_ name: String) -> Bool {
        FileManager.default.fileExists(atPath: url(of: name).path())
    }

    /// Shrinks `data` and stores it. - Returns: whether a file was written.
    @discardableResult
    func store(_ data: Data, as name: String, size: Size) -> Bool {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return false }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: size.maxPixels,
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            return false
        }
        // Again here: a sign-out removed the folder since this was made.
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let target = url(of: name)
        let temporary = directory.appending(path: ".\(UUID().uuidString).tmp")
        guard let destination = CGImageDestinationCreateWithURL(
            temporary as CFURL, UTType.jpeg.identifier as CFString, 1, nil
        ) else { return false }
        CGImageDestinationAddImage(
            destination, image, [kCGImageDestinationLossyCompressionQuality: 0.8] as CFDictionary
        )
        guard CGImageDestinationFinalize(destination) else {
            try? FileManager.default.removeItem(at: temporary)
            return false
        }
        // Moved into place, so the widget never reads half a file.
        try? FileManager.default.removeItem(at: target)
        do {
            try FileManager.default.moveItem(at: temporary, to: target)
            return true
        } catch {
            try? FileManager.default.removeItem(at: temporary)
            return false
        }
    }

    /// Deletes every image not in `names`.
    func prune(keeping names: Set<String>) {
        let files = (try? FileManager.default.contentsOfDirectory(atPath: directory.path())) ?? []
        for file in files where !names.contains(file) {
            try? FileManager.default.removeItem(at: url(of: file))
        }
    }

    /// Removes every image; on sign-out, with the feeds.
    func clear() {
        try? FileManager.default.removeItem(at: directory)
    }
}
