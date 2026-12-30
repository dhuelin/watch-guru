import SwiftUI

/// The foot of a list that arrives a page at a time (DESIGN.md, "More"): a
/// spinner while the next page loads, one button when it failed.
struct ListEndRow: View {

    let end: ListEnd
    let retry: @MainActor () async -> Void

    /// A new identity each time the spinner comes back: one that a list puts
    /// back in the same place shows without its spokes.
    @State private var spinner = UUID()

    var body: some View {
        switch end {
        case .loading:
            Section {
                // Inside a container that stays: the identity of a row's own
                // root is the row's, and a new row would appear again.
                ZStack { ProgressView().id(spinner).accessibilityLabel("Loading") }
                    .frame(maxWidth: .infinity)
                    .onAppear { spinner = UUID() }
            }
            .listRowBackground(Color.clear)
        case .failed:
            // Scrolling does not ask again once a page has failed, so the
            // way on is a button.
            Section {
                Button("Couldn't load more. Try again") { Task { await retry() } }
                    .frame(maxWidth: .infinity)
            }
        case .more, .complete:
            EmptyView()
        }
    }
}

extension View {

    /// On a row: asks for the next page while `isNear`, which is when the row
    /// is one of the last and there is a page to ask for. Again when that
    /// becomes true with the row still on screen: nothing would come into
    /// view to ask.
    ///
    /// The request is in a task of its own: the row's ends when the row
    /// scrolls away, and would take the request with it.
    func asksForMore(_ isNear: Bool, _ ask: @escaping @MainActor () async -> Void) -> some View {
        task(id: isNear) {
            if isNear { Task { await ask() } }
        }
    }
}
