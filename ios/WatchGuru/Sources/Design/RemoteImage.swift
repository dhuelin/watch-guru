import ImageIO
import SwiftUI
import UIKit

/// Loads the app's pictures: posters, stills, faces and logos (#441).
///
/// `AsyncImage` did this before. It keeps nothing once a row is off the
/// screen, so every poster that scrolled back in was read and decoded again,
/// at 500 by 750 pixels whatever the size it was drawn at; and it only knows
/// the small cache all requests share, so a library read offline had few of
/// its posters.
///
/// Here a picture is downloaded once and kept on disk, decoded off the main
/// thread at the size it is drawn at, and kept decoded in memory while there
/// is room.
@MainActor
@Observable
final class ImageLoader {

    static let shared = ImageLoader()

    /// Rises when a picture that could not be loaded is worth another try.
    private(set) var tries = 0

    @ObservationIgnored private let memory = NSCache<NSString, UIImage>()
    private let disk: ImageStore
    private let session: URLSession

    init(directory: URL = .cachesDirectory.appending(path: "images"), session: URLSession? = nil) {
        disk = ImageStore(directory: directory)
        memory.totalCostLimit = 64 << 20
        self.session = session ?? {
            let configuration = URLSessionConfiguration.default
            // They are kept in `disk`.
            configuration.urlCache = nil
            configuration.httpShouldSetCookies = false
            configuration.timeoutIntervalForRequest = 30
            return URLSession(configuration: configuration)
        }()
    }

    /// The connection came back, or the app did: tries again what failed.
    func tryAgain() {
        tries += 1
    }

    /// Forgets every picture, also those on their way: they show what somebody
    /// watches.
    func clear() {
        memory.removeAllObjects()
        disk.clear()
    }

    /// The picture if it is in memory at this size, at once: a row that
    /// scrolls back in has its poster in its first frame.
    func inMemory(_ url: URL, filling size: PixelSize) -> UIImage? {
        memory.object(forKey: Self.key(url, size))
    }

    /// The picture, large enough to fill `size` and no larger.
    func image(at url: URL, filling size: PixelSize) async throws -> UIImage {
        if let image = inMemory(url, filling: size) { return image }
        let generation = disk.generation
        let image = try await Self.load(url, filling: size, session: session, disk: disk, generation: generation)
        guard generation == disk.generation else { return image }
        let cost = Int(image.size.width * image.scale * image.size.height * image.scale) * 4
        memory.setObject(image, forKey: Self.key(url, size), cost: cost)
        return image
    }

    private static func key(_ url: URL, _ size: PixelSize) -> NSString {
        "\(url.absoluteString) \(size.width)x\(size.height)" as NSString // not copy
    }

    // MARK: - Off the main thread

    private nonisolated static func load(
        _ url: URL, filling size: PixelSize, session: URLSession, disk: ImageStore, generation: Int
    ) async throws -> UIImage {
        // Never out of date: a new poster has a new address.
        if let kept = disk.data(for: url), let image = decode(kept, filling: size) {
            return image
        }
        let (data, response) = try await session.data(from: url)
        try Task.checkCancellation()
        guard (response as? HTTPURLResponse)?.statusCode == 200, let image = decode(data, filling: size) else {
            throw URLError(.cannotDecodeContentData)
        }
        disk.store(data, for: url, since: generation)
        return image
    }

    /// Decodes straight to the size needed, so the full picture is never in
    /// memory.
    nonisolated static func decode(_ data: Data, filling size: PixelSize) -> UIImage? {
        let unread = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let source = CGImageSourceCreateWithData(data as CFData, unread),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, unread) as? [CFString: Any],
              let width = (properties[kCGImagePropertyPixelWidth] as? NSNumber)?.doubleValue,
              let height = (properties[kCGImagePropertyPixelHeight] as? NSNumber)?.doubleValue,
              width > 0, height > 0
        else { return nil }
        // To fill, not to fit: a poster standing in for a still is cropped
        // top and bottom, and has to be sharp across.
        let scale = min(1, max(Double(size.width) / width, Double(size.height) / height))
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: Int((max(width, height) * scale).rounded(.up)),
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary).map { UIImage(cgImage: $0) }
    }
}

/// A size on the screen in pixels, rounded up in steps, so that a layout a
/// point wider does not count as another picture.
struct PixelSize: Hashable, Sendable {

    let width: Int
    let height: Int

    private static let step = 32.0

    init(_ size: CGSize, scale: CGFloat) {
        width = Self.pixels(size.width, scale)
        height = Self.pixels(size.height, scale)
    }

    var isEmpty: Bool { width == 0 || height == 0 }

    private static func pixels(_ points: CGFloat, _ scale: CGFloat) -> Int {
        guard points.isFinite, points > 0 else { return 0 }
        return Int((Double(points * scale) / step).rounded(.up) * step)
    }
}

/// A picture from the network, filling the space it is given.
///
/// Three states, as docs/DESIGN.md asks: `placeholder` while it loads,
/// `fallback` when it could not be loaded, and the picture. One that failed
/// is tried again when the connection or the app comes back, and when it is
/// next shown.
///
/// The caller clips: a picture filling its space is larger than it.
struct RemoteImage<Placeholder: View, Fallback: View>: View {

    private let url: URL
    private let contentMode: ContentMode
    private let blur: CGFloat
    private let placeholder: Placeholder
    private let fallback: Fallback

    @Environment(\.displayScale) private var displayScale
    @State private var loaded: Loaded?
    @State private var failed: URL?
    @State private var retries = 0

    init(
        url: URL,
        contentMode: ContentMode = .fill,
        blur: CGFloat = 0,
        @ViewBuilder placeholder: () -> Placeholder,
        @ViewBuilder fallback: () -> Fallback
    ) {
        self.url = url
        self.contentMode = contentMode
        self.blur = blur
        self.placeholder = placeholder()
        self.fallback = fallback()
    }

    var body: some View {
        GeometryReader { space in
            let size = PixelSize(space.size, scale: displayScale)
            ZStack {
                if let image = image(size) {
                    // On the picture alone: an opaque blur over an empty
                    // placeholder would be a black surface.
                    Image(uiImage: image)
                        .resizable()
                        .aspectRatio(contentMode: contentMode)
                        .blur(radius: blur, opaque: blur > 0)
                } else if failed == url {
                    fallback
                } else {
                    placeholder
                }
            }
            .frame(width: space.size.width, height: space.size.height)
            .task(id: Load(url: url, size: size, retries: retries)) {
                await load(size)
            }
            // Only what failed: one on its way must not start over.
            .onChange(of: ImageLoader.shared.tries) {
                if failed == url { retries += 1 }
            }
            // A grid keeps the state of rows that scrolled away; their pictures
            // stay in the memory cache, which has a limit.
            .onDisappear { loaded = nil }
        }
    }

    /// The one for this address: a row can be given another title. While it is
    /// fetched again for a new size, the old one stays.
    private func image(_ size: PixelSize) -> UIImage? {
        if let loaded, loaded.url == url { return loaded.image }
        return ImageLoader.shared.inMemory(url, filling: size)
    }

    private func load(_ size: PixelSize) async {
        guard !size.isEmpty, loaded?.url != url || loaded?.size != size else { return }
        do {
            let image = try await ImageLoader.shared.image(at: url, filling: size)
            guard !Task.isCancelled else { return }
            loaded = Loaded(url: url, size: size, image: image)
            failed = nil
        } catch {
            // Scrolled away or given another size: not a failure.
            guard !Task.isCancelled else { return }
            failed = url
        }
    }

    private struct Loaded {
        let url: URL
        let size: PixelSize
        let image: UIImage
    }

    private struct Load: Hashable {
        let url: URL
        let size: PixelSize
        let retries: Int
    }
}
