import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// When Up Next shows last month's wrap, and what hiding it remembers (#257).
struct MonthlyWrapTests {

    private let calendar = Calendar(identifier: .gregorian)

    private func day(_ day: Int) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: 12))!
    }

    @Test func showsInTheFirstWeekOnly() {
        #expect(MonthlyWrapCard.isShown(on: day(1), calendar: calendar))
        #expect(MonthlyWrapCard.isShown(on: day(7), calendar: calendar))
        #expect(!MonthlyWrapCard.isShown(on: day(8), calendar: calendar))
        #expect(!MonthlyWrapCard.isShown(on: day(31), calendar: calendar))
    }

    @Test func hidingRemembersThatMonth() {
        let wrap = MonthlyWrapResponse(episodes: 10, films: 2, minutes: 600, month: 3, titles: 4, topTitles: [], year: 2026)
        #expect(MonthlyWrapCard.key(wrap) == "2026-03")
    }

    @Test func expectsThePhonesPreviousMonth() {
        #expect(MonthlyWrapCard.previousMonthKey(day(1), calendar: calendar) == "2026-11")
        let january = calendar.date(from: DateComponents(year: 2027, month: 1, day: 3))!
        #expect(MonthlyWrapCard.previousMonthKey(january, calendar: calendar) == "2026-12")
    }
}
