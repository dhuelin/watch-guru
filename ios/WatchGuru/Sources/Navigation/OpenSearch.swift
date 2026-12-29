import SwiftUI

extension EnvironmentValues {
    /// Switches to the Search tab: the action of the empty screens that have
    /// nothing to show until something is watched (#416). Nil where there are
    /// no tabs to switch.
    @Entry var openSearch: (@MainActor () -> Void)?
}

/// "Find something to watch", under an empty screen's message.
struct FindSomethingButton: View {

    @Environment(\.openSearch) private var openSearch

    var body: some View {
        if let openSearch {
            Button("Find something to watch") { openSearch() }
                .buttonStyle(.bordered)
        }
    }
}
