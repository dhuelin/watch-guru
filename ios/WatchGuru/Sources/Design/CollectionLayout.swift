import SwiftUI

/// How a screen of titles is laid out: a shelf of posters, or rows.
///
/// Kept per screen in `@AppStorage`, so it is per device like the
/// appearance: an iPad may well want posters where a phone wants rows.
enum CollectionLayout: String {
    case grid
    case list

    static let libraryKey = "libraryLayout"
    /// Empty until chosen, so Search can keep its own default (a shelf for
    /// trending, rows for results on a phone) until someone picks one.
    static let searchKey = "searchLayout"

    var toggled: CollectionLayout { self == .grid ? .list : .grid }
}

/// The toolbar button that switches a screen between posters and rows.
///
/// The icon shows what a tap switches *to*, the way Files and Photos do it,
/// and the label says it in words, so VoiceOver reads an action rather than
/// a state.
struct CollectionLayoutButton: View {
    let layout: CollectionLayout
    let change: (CollectionLayout) -> Void

    var body: some View {
        Button {
            withAnimation(.snappy) { change(layout.toggled) }
        } label: {
            if layout == .grid {
                Label("Show as list", systemImage: "list.bullet")
            } else {
                Label("Show as grid", systemImage: "square.grid.2x2")
            }
        }
        .sensoryFeedback(.selection, trigger: layout)
    }
}
