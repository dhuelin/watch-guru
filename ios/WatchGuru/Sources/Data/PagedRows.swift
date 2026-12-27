import Foundation

/// A paged list being read to its end (#400).
///
/// The server hands the library out a page at a time, newest first. Each row
/// is kept once: a title added while the pages are being read moves every
/// later row down by one, so the next page starts with the row the last one
/// ended on.
struct PagedRows<Row> {
    let pageSize: Int
    private(set) var rows: [Row] = []
    private var seen = Set<Int64>()

    init(pageSize: Int) {
        self.pageSize = pageSize
    }

    /// Adds a page.
    ///
    /// - Returns: whether to ask for the next one. A page that is not full
    ///   was the last.
    mutating func add(_ page: [Row], id: (Row) -> Int64) -> Bool {
        for row in page where seen.insert(id(row)).inserted {
            rows.append(row)
        }
        return page.count >= pageSize
    }
}

extension PagedRows where Row: Sendable {
    /// Reads a paged list to its end: page 0, then the next, until one is
    /// not full or `maxPages` have been read.
    ///
    /// A page that fails fails the read: half a list is not handed back as
    /// all of it.
    static func readAll(
        pageSize: Int,
        maxPages: Int,
        id: (Row) -> Int64,
        page: (Int) async throws(APIFailure) -> [Row]
    ) async throws(APIFailure) -> [Row] {
        var read = PagedRows(pageSize: pageSize)
        for index in 0..<maxPages {
            let batch = try await page(index)
            guard read.add(batch, id: id) else { break }
        }
        return read.rows
    }
}
