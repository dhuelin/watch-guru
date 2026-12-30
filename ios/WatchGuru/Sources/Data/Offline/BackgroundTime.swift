import UIKit

/// Time to finish what is under way when the app is left (#412).
///
/// A change is sent, or written to the queue, within seconds. Without this,
/// leaving the app in those seconds could leave it neither sent nor kept:
/// iOS suspends an app shortly after it goes to the background. This is what
/// Apple documents for finishing a short task such as sending a message.
/// Sending the queue while the app is closed is a different thing, and is
/// not done here.
@MainActor
enum BackgroundTime {

    /// Asks iOS for time.
    ///
    /// - Parameter work: its name in Xcode's log.
    /// - Returns: what to call when the work is done, from anywhere.
    static func begin(for work: String) -> @Sendable () -> Void {
        let granted = Granted()
        granted.id = UIApplication.shared.beginBackgroundTask(withName: work) {
            // Out of time. iOS ends an app that does not say it has stopped.
            granted.end()
        }
        return { Task { @MainActor in granted.end() } }
    }

    /// One grant of time, given back once.
    @MainActor
    private final class Granted {
        var id = UIBackgroundTaskIdentifier.invalid

        func end() {
            guard id != .invalid else { return }
            UIApplication.shared.endBackgroundTask(id)
            id = .invalid
        }
    }
}
