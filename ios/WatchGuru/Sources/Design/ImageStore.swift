import CryptoKit
import Foundation

/// Downloaded pictures, one file each, in a folder of their own (#441).
///
/// Not a `URLCache`: that one writes and removes when it pleases, and a poster
/// stored a moment before the sign-out could still be there after it. What
/// somebody watches must not stay on a shared device, so ``clear()`` is done
/// when it returns.
///
/// In the caches folder: iOS may empty it when space runs out, and it is in no
/// backup.
final class ImageStore: @unchecked Sendable {

    /// TMDB allows its pictures to be kept for six months.
    static let longest: TimeInterval = 180 * 24 * 60 * 60
    /// How many are written between two looks at the size of the folder.
    private static let writesBetweenTrims = 200

    private let directory: URL
    private let limit: Int
    /// Guards the folder and `writes`. Held while files are written and
    /// deleted, so never waited for on the main thread but in ``clear()``.
    private let lock = NSLock()
    private var writes = 0
    /// Guards `clears` alone, which the main thread reads for every picture.
    private let counter = NSLock()
    private var clears = 0

    init(directory: URL, limit: Int = 250 << 20) {
        self.directory = directory
        self.limit = limit
        // What a clear left when the app was closed in the middle of it.
        let removed = Self.removed(directory)
        Task.detached(priority: .utility) { try? FileManager.default.removeItem(at: removed) }
    }

    /// How often it was cleared. Taken before a download and handed to
    /// ``store(_:for:since:)``, so that one under way during a sign-out leaves
    /// nothing behind.
    var generation: Int { counter.withLock { clears } }

    func data(for url: URL, now: Date = .now) -> Data? {
        let file = file(for: url)
        guard let written = Self.written(file), now.timeIntervalSince(written) < Self.longest else { return nil }
        return try? Data(contentsOf: file)
    }

    /// Keeps a picture, unless the store was cleared since `generation`.
    func store(_ data: Data, for url: URL, since generation: Int) {
        lock.withLock {
            guard generation == self.generation else { return }
            if writes % Self.writesBetweenTrims == 0 { trim() }
            writes += 1
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try? data.write(to: file(for: url), options: .atomic)
        }
    }

    /// Removes every picture.
    ///
    /// The folder is moved out of the way first, which takes no time whatever
    /// it holds; its files are deleted after, off the caller's thread, or at
    /// the next start should the app be closed before that is done.
    func clear() {
        let removed = Self.removed(directory)
        lock.withLock {
            counter.withLock { clears += 1 }
            do {
                try FileManager.default.createDirectory(at: removed, withIntermediateDirectories: true)
                try FileManager.default.moveItem(
                    at: directory, to: removed.appending(path: UUID().uuidString)) // not copy
            } catch {
                // Nothing there, or it cannot be moved: then on the spot.
                try? FileManager.default.removeItem(at: directory)
            }
        }
        Task.detached(priority: .utility) {
            try? FileManager.default.removeItem(at: removed)
        }
    }

    /// Deletes what is too old, then the oldest until there is room again.
    private func trim(now: Date = .now) {
        let files = (try? FileManager.default.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: [.contentModificationDateKey, .fileSizeKey])) ?? []
        var kept: [(file: URL, written: Date, size: Int)] = []
        for file in files {
            let written = Self.written(file) ?? .distantPast
            if now.timeIntervalSince(written) >= Self.longest {
                try? FileManager.default.removeItem(at: file)
            } else {
                kept.append((file, written, (try? file.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0))
            }
        }
        var total = kept.reduce(0) { $0 + $1.size }
        guard total > limit else { return }
        for old in kept.sorted(by: { $0.written < $1.written }) {
            // A fifth to spare, or the next trim would have to delete again.
            guard total > limit / 5 * 4 else { return }
            try? FileManager.default.removeItem(at: old.file)
            total -= old.size
        }
    }

    private func file(for url: URL) -> URL {
        let name = SHA256.hash(data: Data(url.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined()
        return directory.appending(path: name)
    }

    /// Where a cleared folder waits to be deleted.
    private static func removed(_ directory: URL) -> URL {
        directory.deletingLastPathComponent().appending(path: directory.lastPathComponent + "-removed") // not copy
    }

    private static func written(_ file: URL) -> Date? {
        let attributes = try? FileManager.default.attributesOfItem(atPath: file.path(percentEncoded: false))
        return attributes?[.modificationDate] as? Date
    }
}
