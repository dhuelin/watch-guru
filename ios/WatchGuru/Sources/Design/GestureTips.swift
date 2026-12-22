import SwiftUI
import TipKit

/// One-time tips for gestures nothing on screen shows (#336): swiping or
/// touching and holding an episode, touching and holding a title in Library.
///
/// TipKit, as in Apple's own apps. A tip waits until its screen has been used
/// on three different days, so a first look, or a first afternoon, is never
/// covered by advice; it stays until closed or until its gesture is used, and
/// the daily display frequency (`Tips.configure` in WatchGuruApp) keeps a
/// second tip for another day. Android has the same tips and rules
/// (GestureTips.kt).
enum GestureTips {

    /// The day of use a tip first shows on. The rules repeat it as a literal,
    /// which is all the #Rule macro accepts.
    static let visitsBeforeShowing = 3

    /// Once per launch, before any screen can show a tip.
    static func configure() {
        try? Tips.configure([.displayFrequency(.daily)])
    }

    /// A visit to `tip`'s screen with something to use the gesture on.
    /// Counted at most once a day, so going into a title and back, or
    /// switching tabs, is not a visit of its own.
    static func countVisit(_ tip: UsageAnalytics.TipName) async {
        let key = "gestureTipVisitDay.\(tip.rawValue)"
        let today = Calendar.current.startOfDay(for: .now).timeIntervalSince1970
        guard UserDefaults.standard.double(forKey: key) != today else { return }
        UserDefaults.standard.set(today, forKey: key)
        switch tip {
        case .episodes: await EpisodeGesturesTip.visited.donate()
        case .library: await LibraryHoldTip.visited.donate()
        }
    }

    /// The tip's view appeared: `tip_shown`, once per tip and device.
    static func shown(_ tip: UsageAnalytics.TipName) {
        let key = shownKey(tip)
        guard !UserDefaults.standard.bool(forKey: key) else { return }
        UserDefaults.standard.set(true, forKey: key)
        UsageAnalytics.log(.tipShown(tip))
    }

    /// The tip is gone for good: `tip_closed`, once, and only for a tip that
    /// was on screen. A gesture found first has no outcome worth counting.
    fileprivate static func closed(_ tip: UsageAnalytics.TipName, _ outcome: UsageAnalytics.TipOutcome) {
        let key = "gestureTipClosed.\(tip.rawValue)"
        guard UserDefaults.standard.bool(forKey: shownKey(tip)),
              !UserDefaults.standard.bool(forKey: key) else { return }
        UserDefaults.standard.set(true, forKey: key)
        UsageAnalytics.log(.tipClosed(tip, outcome))
    }

    private static func shownKey(_ tip: UsageAnalytics.TipName) -> String {
        "gestureTipShown.\(tip.rawValue)"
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
    /// `TipView` on screen, and the analytics hear how it went away
    /// (docs/ANALYTICS.md). The screen keeps the `TipView` out of its layout
    /// until then, so a List gets no empty row for it, and calls
    /// `GestureTips.shown` when the view really appears.
    func gestureTip<T: Tip>(_ tip: T, name: UsageAnalytics.TipName, isShown: Binding<Bool>) -> some View {
        task {
            for await status in tip.statusUpdates {
                switch status {
                case .available:
                    isShown.wrappedValue = true
                case .invalidated(let reason):
                    isShown.wrappedValue = false
                    GestureTips.closed(name, reason == .actionPerformed ? .used : .closed)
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
