import Foundation
import Observation
import WatchGuruAPI

/// The part of the timeline that is loaded, and where its next page starts
/// (#408).
///
/// Newest first, and each page goes on from the last row of the one before
/// (#514): a viewing that arrives while the pages are being read (a sync, an
/// import) moves every later row down, and by number the next page would
/// start with rows that are here already. Each row is still kept once: where
/// that last row was deleted since, the server starts a moment before it.
///
/// Every page follows the first: it is asked with the filters the first page
/// was asked with, whatever the filter row says by then. A query still being
/// typed must not decide what is added under rows it did not find.
///
/// A row being deleted is hidden, not taken out: a page or a reload that
/// arrives meanwhile must not bring it back, and a delete that fails must
/// find it where it was.
@MainActor
@Observable
final class HistoryPages {

    /// The rows after one row (nil: the newest ones), for one set of filters.
    typealias Fetch = @MainActor (
        _ after: WatchEventResponse?, _ size: Int
    ) async -> Result<[WatchEventResponse], APIFailure>

    /// How a first page or a reload ended.
    enum Loaded: Equatable {
        /// The rows are the ones asked for.
        case done
        /// A first page that failed leaves nothing loaded; a refresh or a
        /// reload that failed leaves the rows it found. `isLoaded` says which.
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

    /// Everything that is loaded, hidden rows too.
    private(set) var rows: [WatchEventResponse] = []
    private(set) var end = ListEnd.more

    /// Whether a first page arrived for what is asked now, so that `rows`
    /// (none, if it found nothing) belong to it. Not while the first page
    /// for other filters is on its way, nor after it failed: the rows still
    /// here then were asked with the filters before.
    private(set) var isLoaded = false

    /// The rows for the screen: the loaded ones without those being deleted.
    var shown: [WatchEventResponse] {
        hidden.isEmpty ? rows : rows.filter { !hidden.contains($0.id) }
    }

    /// Rows a delete took off the screen. An id stays after the server
    /// deleted its row, which costs nothing: ids are not used twice.
    @ObservationIgnored private var hidden = Set<Int64>()

    /// Rows a page; a page with fewer was the last.
    private let pageSize: Int
    /// What the rows were asked with, and every later page is.
    @ObservationIgnored private var fetch: Fetch?
    /// The last row of the last page read, which the next one goes on from.
    @ObservationIgnored private var last: WatchEventResponse?
    /// Counts first pages and reloads; an answer to an older one is dropped.
    @ObservationIgnored private var generation = 0
    /// Whether a first page or a reload is on its way.
    @ObservationIgnored private var replacing = false

    init(pageSize: Int = HistoryPages.page) {
        self.pageSize = pageSize
    }

    /// The first page, in place of whatever was loaded.
    func first(_ fetch: @escaping Fetch) async -> Loaded {
        await first(fetch, keeps: false)
    }

    /// The first page again, with the filters the rows here were asked for
    /// with (a pull): if it fails they stay, as after a reload.
    func refresh(_ fetch: @escaping Fetch) async -> Loaded {
        await first(fetch, keeps: isLoaded)
    }

    private func first(_ fetch: @escaping Fetch, keeps: Bool) async -> Loaded {
        let mine = begin()
        self.fetch = fetch
        if !keeps { isLoaded = false }
        switch await fetch(nil, pageSize) {
        case .success(let page):
            return settle(mine, page, last: page.last, full: page.count >= pageSize)
        case .failure(let failure):
            return keeps ? kept(mine, failure) : failed(mine, failure)
        }
    }

    /// The same rows again, as far down as they were loaded: after an edit
    /// or a delete the list must not shrink back to its first page under the
    /// row that was touched.
    ///
    /// Asked four pages at a time, the most the server gives in one answer,
    /// and no further than `maxWidePages` of those. If it fails, the rows and
    /// their depth stay as they were and the screen keeps its list; a page
    /// that was on its way is dropped, and the foot asks for it again.
    func again() async -> Loaded {
        guard let fetch else { return .done }
        // The rows here were asked with other filters: there is nothing of
        // this fetch to read again, and nothing to keep if it fails.
        guard isLoaded else { return await first(fetch) }
        let mine = begin()
        let one = rows.count <= pageSize
        let size = one ? pageSize : pageSize * Self.wide
        let wanted = one ? 1 : min((rows.count + size - 1) / size, Self.maxWidePages)
        var read = PagedRows<WatchEventResponse>(pageSize: size)
        var last: WatchEventResponse?
        var page = 0
        var full = true
        while full, page < wanted {
            switch await fetch(last, size) {
            case .success(let batch):
                guard mine == generation else { return .replaced }
                full = read.add(batch, id: { $0.id })
                last = batch.last ?? last
                page += 1
            case .failure(let failure):
                return kept(mine, failure)
            }
        }
        return settle(mine, read.rows, last: last, full: full)
    }

    /// The next page, added under the rows.
    ///
    /// Does nothing when everything is here, when a page is already on its
    /// way, while the rows themselves are being replaced, or when no first
    /// page is loaded. After a page that failed only `retry` asks again: the rows near the end stay on
    /// screen, and asking each time one of them is drawn would never stop.
    ///
    /// - Returns: whether the rows changed.
    func more(retry: Bool = false) async -> Bool {
        guard let fetch, !replacing, isLoaded, end == .more || (retry && end == .failed) else {
            return false
        }

        let mine = generation
        let before = rows.count
        end = .loading
        var repeats = 0
        while true {
            let result = await fetch(last, pageSize)
            guard mine == generation else { return false }
            guard case .success(let page) = result else {
                end = .failed
                break
            }
            var seen = Set(rows.map(\.id))
            let fresh = page.filter { seen.insert($0.id).inserted }
            rows += fresh
            last = page.last ?? last
            if page.count < pageSize {
                end = .complete
                break
            }
            if !fresh.isEmpty {
                end = .more
                break
            }
            // A full page of rows that are all here already: the row to go
            // on from was deleted since, and shared its moment with many
            // others. The next page is asked at once, because nothing new on
            // screen means nothing would ask for it; after a few of those
            // the button takes over rather than a loop.
            repeats += 1
            if repeats >= Self.maxRepeats {
                end = .failed
                break
            }
        }
        return rows.count != before
    }

    /// The server's answer to a correction, in its row at once: the reload
    /// after it can take a while, and may fail. In the server's order too, as
    /// another date moves the row within its day. Whether it still fits the
    /// filters is the reload's to say, and so is where the next page starts.
    func correct(_ row: WatchEventResponse) {
        rows = rows.map { $0.id == row.id ? row : $0 }.sorted { $0.watchedAt > $1.watchedAt }
    }

    /// Takes a row off the screen; see `shown`.
    func hide(_ id: Int64) {
        hidden.insert(id)
    }

    /// Puts a hidden row back where it was: a delete the server refused.
    func unhide(_ id: Int64) {
        hidden.remove(id)
    }

    private func begin() -> Int {
        // A page on its way belongs to the rows being replaced.
        if end == .loading { end = .more }
        replacing = true
        generation += 1
        return generation
    }

    private func settle(
        _ mine: Int, _ read: [WatchEventResponse], last: WatchEventResponse?, full: Bool
    ) -> Loaded {
        guard mine == generation else { return .replaced }
        replacing = false
        isLoaded = true
        rows = read
        self.last = last
        end = full ? .more : .complete
        return .done
    }

    /// A refresh or a reload that failed leaves the rows and their depth alone.
    private func kept(_ mine: Int, _ failure: APIFailure) -> Loaded {
        guard mine == generation else { return .replaced }
        replacing = false
        return .failed(failure)
    }

    /// A first page that failed: the screen shows the failure in place of
    /// the list, so nothing counts as loaded and the next reload starts from
    /// the first page.
    private func failed(_ mine: Int, _ failure: APIFailure) -> Loaded {
        guard mine == generation else { return .replaced }
        replacing = false
        rows = []
        last = nil
        end = .more
        return .failed(failure)
    }
}
