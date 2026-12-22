import SwiftUI
import TipKit

/// One-time tips for gestures nothing on screen shows (#336): swiping or
/// touching and holding an episode, touching and holding a title in Library.
///
/// TipKit, as in Apple's own apps. A tip waits until its screen has been
/// opened `visitsBeforeShowing` times, so a first look is never covered by
/// advice; it stays until closed or until its gesture is used, and the daily
/// display frequency (`Tips.configure` in WatchGuruApp) keeps a second tip
/// for another day. Android has the same tips and rules (GestureTips.kt).
enum GestureTips {

    /// The visit a tip first shows on.
    static let visitsBeforeShowing = 3

    /// Once per launch, before any screen can show a tip.
    static func configure() {
        try? Tips.configure([.displayFrequency(.daily)])
    }
}

/// On a title screen of a series, above its episodes.
struct EpisodeGesturesTip: Tip {
    /// A series' episodes shown, once per opening of its title screen.
    static let visited = Tips.Event(id: "episodesVisited")

    var title: Text { Text("Mark episodes faster") }
    var message: Text? {
        Text("Swipe an episode to mark it watched, or touch and hold it to mark all up to here.")
    }
    var image: Image? { Image(systemName: "hand.draw") }

    var rules: [Rule] {
        // A literal: the #Rule macro only accepts a count compared with a
        // constant it can read. Keep it equal to visitsBeforeShowing.
        #Rule(Self.visited) { $0.donations.count >= 3 }
    }
}

/// In Library, above the titles.
struct LibraryHoldTip: Tip {
    /// Library shown with at least one title in it.
    static let visited = Tips.Event(id: "libraryVisited")

    var title: Text { Text("Touch and hold for more") }
    var message: Text? {
        Text("Touch and hold a title to change its status, add it to a list or select several at once.")
    }
    var image: Image? { Image(systemName: "hand.tap") }

    var rules: [Rule] {
        // A literal: the #Rule macro only accepts a count compared with a
        // constant it can read. Keep it equal to visitsBeforeShowing.
        #Rule(Self.visited) { $0.donations.count >= 3 }
    }
}

extension View {

    /// Follows `tip` for this screen: `isShown` says whether to put its
    /// `TipView` on screen, and the analytics hear when it first shows and how
    /// it went away (docs/ANALYTICS.md). The screen keeps the `TipView` out of
    /// its layout until then, so a List gets no empty row for it.
    func gestureTip<T: Tip>(_ tip: T, name: UsageAnalytics.TipName, isShown: Binding<Bool>) -> some View {
        task {
            var seen = false
            for await status in tip.statusUpdates {
                switch status {
                case .available:
                    isShown.wrappedValue = true
                    if !seen {
                        seen = true
                        GestureTipLog.shown(name)
                    }
                case .invalidated(let reason):
                    isShown.wrappedValue = false
                    // Only a tip that was on screen has an outcome worth counting.
                    if seen {
                        UsageAnalytics.log(.tipClosed(name, reason == .actionPerformed ? .used : .closed))
                    }
                    return
                case .pending:
                    isShown.wrappedValue = false
                @unknown default:
                    isShown.wrappedValue = false
                }
            }
        }
    }
}

/// `tip_shown` once per tip and device, however often the tip appears again
/// before it is closed.
private enum GestureTipLog {
    static func shown(_ name: UsageAnalytics.TipName) {
        let key = "gestureTipShown.\(name.rawValue)"
        guard !UserDefaults.standard.bool(forKey: key) else { return }
        UserDefaults.standard.set(true, forKey: key)
        UsageAnalytics.log(.tipShown(name))
    }
}
