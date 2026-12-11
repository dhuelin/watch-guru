import Foundation
import Testing
@testable import WatchGuru

/// When the app asks for an App Store rating (#255).
struct ReviewPromptTests {

    private final class Clock: @unchecked Sendable {
        var date = Date(timeIntervalSince1970: 1_800_000_000)
        func advance(days: Double) { date.addTimeInterval(days * 86_400) }
    }

    private func make(_ clock: Clock, version: String = "1.0") -> (ReviewPrompt, UserDefaults) {
        let defaults = UserDefaults(suiteName: "ReviewPromptTests.\(UUID().uuidString)")!
        return (ReviewPrompt(defaults: defaults, now: { clock.date }, version: version), defaults)
    }

    /// Nine ordinary logs, spread past the minimum days.
    private func warmUp(_ prompt: inout ReviewPrompt, _ clock: Clock) {
        for _ in 0..<9 { _ = prompt.logClosed(rating: nil, streak: nil) }
        clock.advance(days: 4)
    }

    @Test("asks after enough use at a happy moment, then not again soon")
    func asksOnce() {
        let clock = Clock()
        var (prompt, _) = make(clock)
        warmUp(&prompt, clock)
        #expect(prompt.logClosed(rating: 9, streak: nil))
        #expect(!prompt.logClosed(rating: 10, streak: 30))
    }

    @Test("an unhappy moment never asks")
    func notUnhappy() {
        let clock = Clock()
        var (prompt, _) = make(clock)
        warmUp(&prompt, clock)
        #expect(!prompt.logClosed(rating: 6, streak: 3))
        #expect(prompt.logClosed(rating: nil, streak: 7))
    }

    @Test("too early: fewer than 10 logs or fewer than 3 days")
    func tooEarly() {
        let clock = Clock()
        var (prompt, _) = make(clock)
        #expect(!prompt.logClosed(rating: 10, streak: nil))
        for _ in 0..<12 { _ = prompt.logClosed(rating: nil, streak: nil) }
        #expect(!prompt.logClosed(rating: 10, streak: nil))
        clock.advance(days: 3)
        #expect(prompt.logClosed(rating: 10, streak: nil))
    }

    @Test("a new version may ask again, but only 120 days after the last ask")
    func perVersionAndGap() {
        let clock = Clock()
        var (prompt, defaults) = make(clock, version: "1.0")
        warmUp(&prompt, clock)
        #expect(prompt.logClosed(rating: 9, streak: nil))
        var next = ReviewPrompt(defaults: defaults, now: { clock.date }, version: "1.1")
        #expect(!next.logClosed(rating: 9, streak: nil))
        clock.advance(days: 121)
        #expect(next.logClosed(rating: 9, streak: nil))
    }
}
