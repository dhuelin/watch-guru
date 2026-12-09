import Foundation
import Testing
@testable import WatchGuru

/// The calendar's days: a bare air date from the server must land on the
/// same day of the user's own calendar wherever they are, and the window the
/// calendar asks for must cover what the week and month views show.
struct ComingUpTests {

    private func calendar(_ zone: String, firstWeekday: Int = 2) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: zone)!
        calendar.firstWeekday = firstWeekday
        return calendar
    }

    private func utcMidnight(_ year: Int, _ month: Int, _ day: Int) -> Date {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        return utc.date(from: DateComponents(year: year, month: month, day: day))!
    }

    @Test("an air date stays the same day in New York, where UTC midnight is the evening before")
    func westOfGreenwich() {
        let newYork = calendar("America/New_York")
        let day = ComingUpEntry.localDay(fromUTCMidnight: utcMidnight(2026, 12, 11), calendar: newYork)
        let parts = newYork.dateComponents([.year, .month, .day, .hour], from: day)
        #expect(parts.month == 12)
        #expect(parts.day == 11)
        #expect(parts.hour == 0)
    }

    @Test("an air date stays the same day in Auckland")
    func eastOfGreenwich() {
        let auckland = calendar("Pacific/Auckland")
        let day = ComingUpEntry.localDay(fromUTCMidnight: utcMidnight(2026, 12, 11), calendar: auckland)
        #expect(auckland.component(.day, from: day) == 11)
    }

    @Test("the window starts on the week holding the 1st and stays within the server's limit")
    func window() {
        let zurich = calendar("Europe/Zurich")
        let now = zurich.date(from: DateComponents(year: 2026, month: 12, day: 9, hour: 15))!
        let window = ComingUpModel.window(around: now, calendar: zurich)

        // 1 December 2026 is a Tuesday, so a Monday-first week starts on 30 November.
        let start = zurich.dateComponents([.month, .day], from: window.lowerBound)
        #expect(start.month == 11)
        #expect(start.day == 30)
        let days = zurich.dateComponents([.day], from: window.lowerBound, to: window.upperBound).day!
        #expect(days == ComingUpModel.windowDays - 1)
        #expect(window.contains(zurich.startOfDay(for: now)))
    }
}
