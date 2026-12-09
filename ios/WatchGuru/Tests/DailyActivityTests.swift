import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// Which day lands in which cell of the Stats activity grid.
struct DailyActivityTests {

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Zurich")!
        calendar.firstWeekday = 2 // Monday
        return calendar
    }

    /// A calendar day as the API sends it: midnight UTC.
    private func day(_ year: Int, _ month: Int, _ day: Int, minutes: Int64) -> DayBucket {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC")!
        let date = utc.date(from: DateComponents(year: year, month: month, day: day))!
        return DayBucket(date: date, minutes: minutes, viewings: 1)
    }

    /// Wednesday 9 December 2026, late evening in Zurich.
    private var today: Date {
        calendar.date(from: DateComponents(year: 2026, month: 12, day: 9, hour: 23, minute: 30))!
    }

    @Test("26 columns of 7, the last one this week from Monday")
    func shape() {
        let columns = DailyActivity.columns(byDay: [], today: today, calendar: calendar)

        #expect(columns.count == 26)
        #expect(columns.allSatisfy { $0.count == 7 })
        #expect(columns.last?.first?.day == DateComponents(year: 2026, month: 12, day: 7))
        // Thursday to Sunday of this week have not happened yet.
        #expect(columns.last?.suffix(4).allSatisfy { $0.day == nil } == true)
        #expect(DailyActivity.totalDays(columns) == 25 * 7 + 3)
    }

    @Test("a day from the API lands on the same calendar day, whatever the phone's zone")
    func placesDays() {
        let columns = DailyActivity.columns(
            byDay: [day(2026, 12, 9, minutes: 90), day(2026, 12, 8, minutes: 30)],
            today: today, calendar: calendar)
        let thisWeek = columns.last!

        #expect(thisWeek[2].day == DateComponents(year: 2026, month: 12, day: 9))
        #expect(thisWeek[2].minutes == 90)
        #expect(thisWeek[1].minutes == 30)
        #expect(DailyActivity.activeDays(columns) == 2)
    }

    @Test("levels are thirds of the busiest day")
    func levels() {
        #expect(DailyActivity.level(0, peak: 300) == 0)
        #expect(DailyActivity.level(50, peak: 300) == 1)
        #expect(DailyActivity.level(150, peak: 300) == 2)
        #expect(DailyActivity.level(300, peak: 300) == 3)
    }
}
