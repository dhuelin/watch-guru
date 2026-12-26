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
