import Foundation
import Observation
import WatchGuruAPI

/// What the foot of the timeline shows (#408).
enum HistoryEnd: Equatable {
    /// There may be more: the last rows coming into view ask for it.
    case more
    /// The next page is on its way.
    case loading
    /// The next page failed. A button asks again; scrolling does not.
    case failed
    /// Everything is here.
    case complete
}

/// The part of the timeline that is loaded, and where its next page starts
/// (#408).
///
/// The server hands the history out by position, newest first. Each row is
/// kept once: a viewing that arrives while the pages are being read (a sync,
/// an import) moves every later row down, so the next page starts with rows
/// the last one ended on.
///
/// Every page follows the first: it is asked with the filters the first page
/// was asked with, whatever the filter row says by then. A query still being
/// typed must not decide what is added under rows it did not find.
@MainActor
@Observable
final class HistoryPages {

    /// One page of the history, by position, for one set of filters.
    typealias Fetch = @MainActor (_ page: Int, _ size: Int) async -> Result<[WatchEventResponse], APIFailure>

    /// How a first page or a reload ended.
    enum Loaded: Equatable {
        /// The rows are the ones asked for.
        case done
        /// Nothing is loaded now.
        case failed(APIFailure)
        /// A newer load began meanwhile and owns the rows.
        case replaced
    }

    /// Rows a page: the server's own default.
    nonisolated static let page = 50
    /// How many rows from the end the next page is asked for.
    nonisolated static let ahead = 10
    /// A reload asks for this many pages in one answer (200 rows, the
    /// server's most).
    private nonisolated static let wide = 4
    /// A reload reads this many wide pages at most: 5,000 viewings.
    private nonisolated static let maxWidePages = 25
    /// Full pages in a row with nothing new before the retry button takes
    /// over.
    private nonisolated static let maxRepeats = 5

    private(set) var rows: [WatchEventResponse] = []
    private(set) var end = HistoryEnd.more

    /// Rows a page; a page with fewer was the last.
    private let pageSize: Int
    /// What the rows were asked with, and every later page is.
    @ObservationIgnored private var fetch: Fetch?
    /// How many pages the rows stand for, which is the next one to ask for.
    @ObservationIgnored private var nextPage = 0
    /// Counts first pages and reloads; an answer to an older one is dropped.
    @ObservationIgnored private var generation = 0
    /// Whether a first page or a reload is on its way.
    @ObservationIgnored private var replacing = false

    init(pageSize: Int = HistoryPages.page) {
        self.pageSize = pageSize
    }

    /// The first page, in place of whatever was loaded.
    func first(_ fetch: @escaping Fetch) async -> Loaded {
        let mine = begin()
        self.fetch = fetch
        switch await fetch(0, pageSize) {
        case .success(let page):
            return settle(mine, page, pages: 1, full: page.count >= pageSize)
        case .failure(let failure):
            return failed(mine, failure)
        }
    }

    /// The same rows again, as far down as they were loaded: after an edit
    /// or a delete the list must not shrink back to its first page under the
    /// row that was touched.
    ///
    /// Asked four pages at a time, the most the server gives in one answer,
    /// and no further than `maxWidePages` of those.
    func again() async -> Loaded {
        guard let fetch else { return .done }
        if nextPage <= 1 { return await first(fetch) }

        let mine = begin()
        let wide = pageSize * Self.wide
        let wanted = min((nextPage + Self.wide - 1) / Self.wide, Self.maxWidePages)
        var read = PagedRows<WatchEventResponse>(pageSize: wide)
        var page = 0
        var full = true
        while full, page < wanted {
            switch await fetch(page, wide) {
            case .success(let batch):
                guard mine == generation else { return .replaced }
                full = read.add(batch, id: { $0.id })
                page += 1
            case .failure(let failure):
                return failed(mine, failure)
            }
        }
        return settle(mine, read.rows, pages: page * Self.wide, full: full)
    }

    /// The next page, added under the rows.
    ///
    /// Does nothing when everything is here, when a page is already on its
    /// way, or while the rows themselves are being replaced. After a page
    /// that failed only `retry` asks again: the rows near the end stay on
    /// screen, and asking each time one of them is drawn would never stop.
    ///
    /// - Returns: whether the rows changed.
    func more(retry: Bool = false) async -> Bool {
        guard let fetch, !replacing, end == .more || (retry && end == .failed) else { return false }

        let mine = generation
        let before = rows.count
        end = .loading
        var repeats = 0
        while true {
            let result = await fetch(nextPage, pageSize)
            guard mine == generation else { return false }
            guard case .success(let page) = result else {
                end = .failed
                break
            }
            var seen = Set(rows.map(\.id))
            let fresh = page.filter { seen.insert($0.id).inserted }
            rows += fresh
            nextPage += 1
            if page.count < pageSize {
                end = .complete
                break
            }
            if !fresh.isEmpty {
                end = .more
                break
            }
            // A full page of rows that are all here already: a sync is
            // adding viewings faster than the pages are read. The next page
            // is asked at once, because nothing new on screen means nothing
            // would ask for it; after a few of those the button takes over
            // rather than a loop.
            repeats += 1
            if repeats >= Self.maxRepeats {
                end = .failed
                break
            }
        }
        return rows.count != before
    }

    private func begin() -> Int {
        // A page on its way belongs to the rows being replaced.
        if end == .loading { end = .more }
        replacing = true
        generation += 1
        return generation
    }

    private func settle(_ mine: Int, _ read: [WatchEventResponse], pages: Int, full: Bool) -> Loaded {
        guard mine == generation else { return .replaced }
        replacing = false
        rows = read
        nextPage = pages
        end = full ? .more : .complete
        return .done
    }

    /// The screen shows the failure in place of the list, so nothing counts
    /// as loaded: the next reload starts from the first page.
    private func failed(_ mine: Int, _ failure: APIFailure) -> Loaded {
        guard mine == generation else { return .replaced }
        replacing = false
        rows = []
        nextPage = 0
        end = .more
        return .failed(failure)
    }
}
