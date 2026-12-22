import SwiftUI

/// The only screen an app below the minimum version shows (#327): the
/// backend no longer serves it, so anything else would fail screen by screen.
struct UpdateRequiredView: View {

    let storeURL: URL
    @Environment(\.openURL) private var openURL

    var body: some View {
        ContentUnavailableView {
            Label("Update Watch Guru", systemImage: "arrow.down.app.fill")
        } description: {
            Text("This version of Watch Guru no longer works. Update to keep tracking what you watch. Your library is safe.")
        } actions: {
            Button("Update") { openURL(storeURL) }
                .prominentAction()
        }
    }
}

#Preview {
    UpdateRequiredView(storeURL: AppUpdate.fallbackStoreURL)
}
