import Foundation
import Testing
@testable import WatchGuru

/// When the app asks for an App Store rating (#255).
struct ReviewPromptTests {

    private final class Clock: @unchecked Sendable {
        var date = Date(timeIntervalSince1970: 1_800_000_000)
        func advance(days: Double) { date.addTimeInterval(days * 86_400) }
    }

    /// A fresh suite per test, removed again when the test ends.
    private final class TestDefaults {
        let name = "ReviewPromptTests.\(UUID().uuidString)"
        lazy var defaults = UserDefaults(suiteName: name)!
        lazy var widget: WidgetMarkCount = {
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            return WidgetMarkCount(directory: directory)
        }()
        private var directory: URL { FileManager.default.temporaryDirectory.appending(path: name) }
        deinit {
            UserDefaults.standard.removePersistentDomain(forName: name)
            try? FileManager.default.removeItem(at: directory)
        }
    }

    private let suite = TestDefaults()
    private let clock = Clock()

    private func prompt(version: String = "1.0") -> ReviewPrompt {
        ReviewPrompt(defaults: suite.defaults, widget: suite.widget, now: { [clock] in clock.date }, version: version)
    }

    /// Logged viewings, then the days past the minimum.
    private func use(logs: Int, days: Double = 4) {
        for _ in 0..<logs { prompt().record() }
        clock.advance(days: days)
    }

    @Test("asks on Done at a happy moment after enough use, then not again soon")
    func asksOnce() {
        use(logs: 10)
        #expect(prompt().shouldAsk(rating: 9, streak: nil))
        #expect(!prompt().shouldAsk(rating: 10, streak: 30))
    }

    @Test("viewings closed with Next count too: 9 of them, then a Done")
    func nextCounts() {
        use(logs: 9)
        prompt().record() // the tenth, closed with Done
        #expect(prompt().shouldAsk(rating: nil, streak: 7))
    }

    @Test("episodes marked from the widget count, and so does the day of the first (#576)")
    func widgetCounts() {
        #expect(!prompt().hasRecorded)
        for _ in 0..<6 { suite.widget.record(at: clock.date) }
        #expect(prompt().hasRecorded)
        clock.advance(days: 4)
        for _ in 0..<3 { prompt().record() }
        #expect(!prompt().shouldAsk())
        prompt().record() // six from the widget and four in the app
        #expect(prompt().shouldAsk())
    }

    @Test("somebody who only uses the widget is asked too")
    func onlyWidget() {
        for _ in 0..<10 { suite.widget.record(at: clock.date) }
        clock.advance(days: 2)
        #expect(!prompt().shouldAsk())
        clock.advance(days: 1)
        #expect(prompt().shouldAsk())
    }

    @Test("starting over forgets the widget's count")
    func clears() {
        suite.widget.record(at: clock.date)
        suite.widget.clear()
        #expect(suite.widget.read() == nil)
        #expect(!prompt().hasRecorded)
    }

    @Test("an unhappy moment never asks")
    func notUnhappy() {
        use(logs: 10)
        #expect(!prompt().shouldAsk(rating: 6, streak: 3))
        #expect(!prompt().shouldAsk(rating: nil, streak: nil))
        #expect(prompt().shouldAsk(rating: nil, streak: 7))
    }

    @Test("too early: fewer than 10 logs or fewer than 3 days")
    func tooEarly() {
        use(logs: 9, days: 10)
        #expect(!prompt().shouldAsk(rating: 10, streak: nil))
        use(logs: 3, days: 0)
        #expect(prompt().shouldAsk(rating: 10, streak: nil))

        let fresh = TestDefaults()
        let early = ReviewPrompt(
            defaults: fresh.defaults, widget: fresh.widget, now: { [clock] in clock.date }, version: "1.0"
        )
        for _ in 0..<12 { early.record() }
        clock.advance(days: 2)
        #expect(!early.shouldAsk(rating: 10, streak: nil))
    }

    @Test("a new version may ask again, but only 120 days after the last ask")
    func perVersionAndGap() {
        use(logs: 10)
        #expect(prompt(version: "1.0").shouldAsk(rating: 9, streak: nil))
        #expect(!prompt(version: "1.1").shouldAsk(rating: 9, streak: nil))
        clock.advance(days: 121)
        #expect(prompt(version: "1.1").shouldAsk(rating: 9, streak: nil))
    }

    @Test("the same version never asks twice, even after 120 days")
    func sameVersionOnce() {
        use(logs: 10)
        #expect(prompt().shouldAsk(rating: 9, streak: nil))
        clock.advance(days: 200)
        #expect(!prompt().shouldAsk(rating: 9, streak: nil))
    }

    @Test("a moment that is happy by itself keeps to the same limits")
    func finishedSeries() {
        use(logs: 9)
        #expect(!prompt().shouldAsk())
        prompt().record()
        #expect(prompt().shouldAsk())
        #expect(!prompt().shouldAsk())
        #expect(!prompt().shouldAsk(rating: 10, streak: 30))
    }
}
