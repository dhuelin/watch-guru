import SwiftUI

extension View {

    /// Pull to refresh whose request outlives the gesture.
    ///
    /// SwiftUI cancels the task of a plain `.refreshable` as soon as the view
    /// under it is rebuilt, which a load does by changing the screen's state.
    /// The request then ended as "cancelled" and the screen showed "Couldn't
    /// load this" over a library that was fine. Running the load in a task of
    /// its own lets it finish; the spinner still waits for it.
    func pullToRefresh(_ action: @escaping @MainActor () async -> Void) -> some View {
        refreshable {
            await Task { @MainActor in await action() }.value
        }
    }
}
