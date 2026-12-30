import Foundation
import Observation
import WatchGuruAPI

/// Where an import is up to.
///
/// Genuinely exclusive states rather than a pile of flags: a file cannot be
/// being read while a preview is on screen, and the result replaces the
/// preview rather than sitting underneath it.
enum ImportStage {
    /// Nothing chosen yet. What the screen opens on.
    case choosing
    case reading
    /// A big file being matched in batches: rows done, rows in the file.
    case matching(done: Int, total: Int)
    case previewing(ImportPreviewResponse)
    case committing(ImportPreviewResponse)
    case finished(ImportResultResponse)
}

/// Reading somebody's history in from a file they exported somewhere else.
///
/// The two server calls are deliberately two: the preview writes nothing to
/// the user's library, and the commit writes only what is still selected when
/// they press the button. That is why the selection lives here rather than
/// being worked out at send time — an import nobody got to disagree with is
/// worse than no import, because undoing four hundred wrong rows by hand is
/// the worst first hour this app could offer.
@Observable
@MainActor
final class ImportModel {

    private let client: WatchGuruClient

    /// Called once an import has ended, however it ended: what is on other
    /// screens may no longer be all there is.
    var onCommitted: (() -> Void)?

    var stage: ImportStage = .choosing
    /// Rows sent so far while committing in slices, for the progress line.
    var commitProgress: (done: Int, total: Int)?
    var failureMessage: String?

    /// Every row that will be sent, and the title it will be recorded against.
    ///
    /// A row is included exactly when it has an entry here, so a matched row
    /// switched off and an ambiguous row never resolved are the same thing to
    /// the commit — which is what stops an unresolved row being sent against a
    /// title the app picked and the user never saw.
    private(set) var chosen: [String: Int64] = [:]

    init(client: WatchGuruClient) {
        self.client = client
    }

    /// Rows per commit request. Small enough that one finishes well inside a
    /// request timeout on the server's single shared CPU.
    static let commitSlice = 250

    /// A backstop on preview batches; the server normally ends them first.
    private static let maximumBatches = 200

    var selectedCount: Int { chosen.count }

    func isSelected(_ row: ImportRowResponse) -> Bool { chosen[row.sourceRef] != nil }

    func chosenTitle(for row: ImportRowResponse) -> Int64? { chosen[row.sourceRef] }

    func fileChosen(_ url: URL) async {
        stage = .reading
        // Off the main actor: `ImportFile` allows a five-megabyte file, and
        // reading and decoding one where the interface is drawn is a visible
        // hitch on the screen that is meant to be saying it is working.
        let read = await Task.detached { ImportFile.read(at: url) }.value
        // Here and below: the user has left the screen, so there is nobody to
        // tell, and what the client reports then is no failure.
        guard !Task.isCancelled else { return }
        let file: ImportFile.Contents
        switch read {
        case .success(let contents):
            file = contents
        case .failure(let problem):
            failureMessage = problem.message
            stage = .choosing
            return
        }
        do {
            var preview = try await client.previewImport(file: file, fileName: url.lastPathComponent, stepwise: true)
            // A big file comes back a batch at a time. The server holds it, so
            // each next batch is a small request, and it ends the batches
            // itself once one settles nothing. The cap is only a backstop.
            var batches = 0
            while let continuation = preview.continuation,
                  let pending = preview.pendingRows, pending > 0, batches < Self.maximumBatches {
                guard !Task.isCancelled else { return }
                batches += 1
                let total = preview.totalRows ?? pending
                stage = .matching(done: total - pending, total: total)
                do {
                    preview = try await client.continueImportPreview(continuation: continuation)
                } catch {
                    return matchingStopped()
                }
            }
            if preview.continuation != nil {
                let total = preview.totalRows ?? preview.rows.count
                stage = .matching(done: total, total: total)
            }
            do {
                preview = try await client.withAllRows(preview)
            } catch {
                return matchingStopped()
            }
            guard !Task.isCancelled else { return }
            // The server sends no reference twice (#593). An app must not end
            // on it all the same.
            chosen = Dictionary(
                preview.rows.compactMap { row -> (String, Int64)? in
                    guard row.status == .matched, let titleId = row.titleId else { return nil }
                    return (row.sourceRef, titleId)
                },
                uniquingKeysWith: { first, _ in first }
            )
            stage = .previewing(preview)
            UsageAnalytics.log(.importStarted(UsageAnalytics.ImportSource(preview.source)))
        } catch {
            guard !Task.isCancelled else { return }
            failureMessage = String(localized: "The file could not be checked. Try again.")
            stage = .choosing
            UsageAnalytics.log(.errorShown(.import))
        }
    }

    /// Usually a server restart, which loses the kept file.
    private func matchingStopped() {
        guard !Task.isCancelled else { return }
        failureMessage = String(localized: "Matching stopped part-way. Choose the file again to carry on; nothing has been added yet.")
        stage = .choosing
        UsageAnalytics.log(.errorShown(.import))
    }

    /// What the selected rows add up to, for the summary in place of a list.
    struct Summary: Equatable {
        var episodes = 0
        var shows = 0
        var titles = 0
        var watchlist = 0
        var lists = 0

        var isEmpty: Bool { episodes == 0 && titles == 0 && watchlist == 0 && lists == 0 }
    }

    /// Counts only what is still selected, so switching a row off in the
    /// list is reflected in the totals and the button at once.
    func summary(of rows: [ImportRowResponse]) -> Summary {
        var summary = Summary()
        var shows = Set<Int64>()
        for row in rows {
            guard let titleId = chosen[row.sourceRef] else { continue }
            if row.sourceRef.hasPrefix("watchlist:") {
                summary.watchlist += 1
            } else if Self.listName(of: row.sourceRef) != nil {
                summary.lists += 1
            } else if row.episodeId != nil {
                summary.episodes += 1
                shows.insert(titleId)
            } else {
                summary.titles += 1
            }
        }
        summary.shows = shows.count
        return summary
    }

    /// The list a row goes on (#256), or nil for any other row. The server
    /// marks such a row "list:<name, percent-encoded>:<ref>"; it records no
    /// viewing.
    nonisolated static func listName(of sourceRef: String) -> String? {
        let prefix = "list:"
        guard sourceRef.hasPrefix(prefix) else { return nil }
        let rest = sourceRef.dropFirst(prefix.count)
        guard let end = rest.firstIndex(of: ":"),
              let name = String(rest[..<end]).removingPercentEncoding?
                .trimmingCharacters(in: .whitespaces),
              !name.isEmpty else { return nil }
        return name
    }

    /// Turns a resolved row off, or back on against the title it resolved to.
    func toggle(_ row: ImportRowResponse) {
        if chosen[row.sourceRef] != nil {
            chosen[row.sourceRef] = nil
        } else if let resolved = row.titleId ?? row.candidates.first?.titleId {
            chosen[row.sourceRef] = resolved
        }
    }

    /// Settles an ambiguous row on one of the candidates.
    ///
    /// Choosing also selects the row: somebody who has just said *that one*
    /// has said everything a second tap would say.
    func choose(_ row: ImportRowResponse, titleId: Int64) {
        chosen[row.sourceRef] = titleId
    }

    func commit() async {
        guard case .previewing(let preview) = stage else { return }
        let selections = preview.rows.compactMap { row -> ImportSelection? in
            guard let titleId = chosen[row.sourceRef] else { return nil }
            // Argument order is the generated initialiser's, which is
            // alphabetical; Swift requires the call to match the declaration.
            //
            // `watchedAt` is handed straight back rather than converted: it is
            // the server's own value returning to it, and a timezone shift
            // applied on the way out would move a viewing to the day before.
            return ImportSelection(
                episodeId: row.episodeId,
                // Which episode, for a series picked by hand: only the server
                // can find it, now that it knows the series (#445).
                episodeName: row.episodeName,
                episodeNumber: row.episodeNumber,
                rating: row.rating,
                seasonNumber: row.seasonNumber,
                sourceRef: row.sourceRef,
                titleId: titleId,
                titleText: row.titleText,
                watchedAt: row.watchedAt
            )
        }
        guard !selections.isEmpty else { return }
        let source = UsageAnalytics.ImportSource(preview.source)

        stage = .committing(preview)
        defer {
            commitProgress = nil
            onCommitted?()
        }
        // In slices: a TV Time history is ten thousand episodes, more than
        // the server takes in one request and longer than one should run.
        // Each row is written on its own and a repeat is a no-op, so a slice
        // that fails after others landed can simply be tried again.
        var imported = 0, skipped = 0, failed = 0
        var problems: [String] = []
        var sent = 0
        for start in stride(from: 0, to: selections.count, by: Self.commitSlice) {
            commitProgress = (done: start, total: selections.count)
            let slice = Array(selections[start..<min(start + Self.commitSlice, selections.count)])
            do {
                let result = try await client.commitImport(rows: slice)
                imported += result.imported
                skipped += result.skipped
                failed += result.failed
                // A series can go on in the next slice, and what to do about
                // the failed ones is said once, at the end.
                problems = problems.filter { !result.problems.contains($0) } + result.problems
                sent += slice.count
            } catch {
                failureMessage = sent == 0
                    ? String(localized: "That import did not go through. Nothing was added.")
                    : String(localized: "The import stopped part-way. Import the same file again to add the rest; nothing is added twice.")
                stage = sent == 0 ? .previewing(preview)
                    : .finished(ImportResultResponse(failed: failed, imported: imported, problems: problems, skipped: skipped))
                UsageAnalytics.log(.importFailed(source))
                return
            }
        }
        stage = .finished(ImportResultResponse(failed: failed, imported: imported, problems: problems, skipped: skipped))
        UsageAnalytics.log(.importFinished(source, items: imported))
    }

    /// Back to the start, for a second file.
    func startOver() {
        chosen = [:]
        stage = .choosing
    }
}

/// Turning a chosen file into text, off the main actor.
///
/// Outside `ImportModel` rather than nested in it: a type nested in a
/// `@MainActor` class inherits that isolation, and a failure that cannot leave
/// the main actor is no use to a read that deliberately happens away from it.
enum ImportFile {

    /// The server's own cap on a preview body, checked here so an oversized
    /// export is refused before it is uploaded over a phone connection.
    static let maximumCharacters = 10_000_000

    /// Why a file could not be turned into rows, before the server sees it.
    enum ReadFailure: Error, Sendable {
        case unreadable
        case tooLarge

        var message: String {
            switch self {
            case .unreadable: return String(localized: "That file could not be read.")
            case .tooLarge: return String(localized: "That file is too large to import.")
            }
        }
    }

    /// What a picked file turned into: text for every export but one, and
    /// the raw bytes for a ZIP (Letterboxd's), which the server unpacks.
    enum Contents: Sendable {
        case text(String)
        case zip(Data)
    }

    /// Reads the whole file as text, or as bytes when it is a ZIP.
    ///
    /// The picker hands back a URL the app is not otherwise allowed to open,
    /// so the security-scoped resource has to be claimed and released around
    /// the read — without that, a file chosen from iCloud Drive or another
    /// app's container fails with a permission error rather than a missing one.
    static func read(at url: URL) -> Result<Contents, ReadFailure> {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }

        guard let data = try? Data(contentsOf: url) else { return .failure(.unreadable) }
        // "PK\u{3}\u{4}": a ZIP whatever its name says. Base64 grows it by a
        // third, and that is what the server's limit counts.
        if data.starts(with: [0x50, 0x4B, 0x03, 0x04]) {
            guard (data.count + 2) / 3 * 4 <= maximumCharacters else { return .failure(.tooLarge) }
            return .success(.zip(data))
        }
        // Exports are UTF-8 in practice; a Latin-1 fallback costs nothing and
        // turns a file that would simply fail into one the parser can judge.
        guard let text = String(data: data, encoding: .utf8)
            ?? String(data: data, encoding: .isoLatin1) else {
            return .failure(.unreadable)
        }
        // UTF-16 length, as the server's limit counts it; `count` would walk
        // every grapheme of a seven-megabyte file to get a smaller number.
        guard text.utf16.count <= maximumCharacters else { return .failure(.tooLarge) }
        return .success(.text(text))
    }
}
