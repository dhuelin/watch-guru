import Foundation

/// What the foot of a list that arrives a page at a time shows (#408, #515).
enum ListEnd: Equatable {
    /// There may be more: the last rows coming into view ask for it.
    case more
    /// The next page is on its way.
    case loading
    /// The next page failed. A button asks again; scrolling does not.
    case failed
    /// Everything is here.
    case complete
}

/// Where a list with numbered pages stands: which page comes next, what its
/// foot shows, and which answers still belong to it.
///
/// A reload drops a page that is on its way: that page follows the rows the
/// reload replaces.
struct PageCount: Equatable {

    /// Rows a page; a page with fewer was the last.
    let size: Int
    private(set) var next = 0
    private(set) var end = ListEnd.complete
    private var generation = 0
    private var reloading = false

    init(size: Int) { self.size = size }

    /// Whether the last rows on screen should ask for the next page.
    var canAsk: Bool { end == .more && !reloading }

    /// The first page is asked for. Hand the number back to `endReload`.
    mutating func beginReload() -> Int {
        generation += 1
        reloading = true
        return generation
    }

    /// The first page arrived with this many rows, or failed (nil).
    ///
    /// - Returns: whether the answer still counts; a newer reload owns the
    ///   list otherwise.
    mutating func endReload(_ reload: Int, rows: Int?) -> Bool {
        guard reload == generation else { return false }
        reloading = false
        if let rows {
            next = 1
            end = rows < size ? .complete : .more
        } else if end == .loading {
            // The rows stay, without the page that was dropped: nothing new
            // comes into view to ask for it, so the button does.
            end = .failed
        }
        return true
    }

    /// The next page is asked for; `retry` is the button under one that
    /// failed. Nil when there is nothing to ask now.
    mutating func beginPage(retry: Bool = false) -> Int? {
        guard !reloading, end == .more || (retry && end == .failed) else { return nil }
        end = .loading
        return generation
    }

    /// The next page arrived with this many rows, or failed (nil).
    ///
    /// - Returns: whether its rows go under the list.
    mutating func endPage(_ page: Int, rows: Int?) -> Bool {
        guard page == generation else { return false }
        guard let rows else {
            end = .failed
            return false
        }
        next += 1
        end = rows < size ? .complete : .more
        return true
    }
}
