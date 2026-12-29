import Foundation
import Network

/// Says when the phone gets a connection back (#412).
///
/// Changes made in a tunnel used to wait for the next time the app came to
/// the foreground: someone who kept it open on the way out of the tunnel
/// watched "3 changes waiting to sync" stay put with full signal. The system
/// says when the connection is back, so nothing here polls.
///
/// Only while the app is in use. Sending what the widget queued while the app
/// is closed needs background work, which is another change.
enum Reachability {

    /// One element each time a connection comes back, for as long as
    /// somebody listens.
    static func returns() -> AsyncStream<Void> {
        AsyncStream { continuation in
            let watch = PathWatch()
            watch.monitor.pathUpdateHandler = { path in
                if watch.edge.now(path.status == .satisfied) { continuation.yield() }
            }
            continuation.onTermination = { _ in watch.monitor.cancel() }
            watch.monitor.start(queue: DispatchQueue(label: "dev.huelin.watchguru.reachability"))
        }
    }

    /// The monitor and what it last said. Touched only on the monitor's own
    /// serial queue once started, which is what makes it safe to hand to the
    /// handlers above.
    private final class PathWatch: @unchecked Sendable {
        let monitor = NWPathMonitor()
        var edge = ReturnEdge()
    }
}

/// Tells a connection that came back from one that was there all along.
///
/// The system reports the current path as soon as it is asked, and again
/// whenever anything about it changes; only the step from "no connection" to
/// "a connection" is a return.
struct ReturnEdge {

    /// Nil until the first report, which says how things are and is never a
    /// return by itself: the app syncs when it comes to the foreground anyway.
    private var online: Bool?

    /// - Returns: true when `reachable` is the first "yes" after a "no".
    mutating func now(_ reachable: Bool) -> Bool {
        defer { online = reachable }
        return reachable && online == false
    }
}
