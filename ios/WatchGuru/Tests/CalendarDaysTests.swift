import Foundation
import Testing
import WatchGuruAPI
@testable import WatchGuru

/// The server's days on phones that are elsewhere or count in another
/// calendar (#678).
struct CalendarDaysTests {

    private static func calendar(_ identifier: Calendar.Identifier, _ zone: String) -> Calendar {
        var calendar = Calendar(identifier: identifier)
        calendar.timeZone = TimeZone(identifier: zone)!
        return calendar
    }

    private static let phones = [
        calendar(.gregorian, "America/Sao_Paulo"),
        calendar(.gregorian, "Pacific/Auckland"),
        calendar(.buddhist, "Asia/Bangkok"),
        calendar(.japanese, "Asia/Tokyo"),
        calendar(.islamicUmmAlQura, "Asia/Riyadh"),
    ]

    private static func midnightUTC(_ year: Int, _ month: Int, _ day: Int) -> Date {
        Calendar.server.date(from: DateComponents(year: year, month: month, day: day))!
    }

    @Test("a day from the server starts at midnight of that day on the phone", arguments: phones)
    func fromTheServer(phone: Calendar) {
        let start = phone.startOfDay(fromServer: Self.midnightUTC(2027, 1, 1))

        #expect(phone.startOfDay(for: start) == start)
        let parts = phone.gregorian.dateComponents([.year, .month, .day], from: start)
        #expect([parts.year, parts.month, parts.day] == [2027, 1, 1])
    }

    @Test("a day chosen on the phone is sent as that day", arguments: phones)
    func toTheServer(phone: Calendar) {
        let evening = phone.gregorian.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 21))!

        #expect(WatchGuruClient.asDayInUTC(evening, calendar: phone) == Self.midnightUTC(2026, 12, 31))
    }

    @Test("a day in the widget's feed is written and read alike", arguments: phones)
    func inTheWidgetsFeed(phone: Calendar) {
        let start = phone.startOfDay(fromServer: Self.midnightUTC(2027, 1, 1))

        #expect(ComingUpFeed.dayString(start, calendar: phone) == "2027-01-01")
        #expect(ComingUpFeed.date(of: "2027-01-01", calendar: phone) == start)
    }

    @Test("last month's wrap is asked for by the server's month", arguments: phones)
    func previousMonth(phone: Calendar) {
        let january = phone.gregorian.date(from: DateComponents(year: 2027, month: 1, day: 3, hour: 12))!

        #expect(MonthlyWrapCard.previousMonthKey(january, calendar: phone) == "2026-12")
        #expect(MonthlyWrapCard.isShown(on: january, calendar: phone))
    }

    @Test("a month of the chart keeps its Gregorian name", arguments: phones)
    func monthOfTheChart(phone: Calendar) {
        let march = MonthBucket(minutes: 60, month: 3, viewings: 1, year: 2026)

        #expect(MonthlyBreakdown.label(march, locale: Locale(identifier: "en_US"), calendar: phone) == "Mar 2026")
    }

    @Test("a film out on 1 January is of that year, wherever the phone is")
    func releaseYear() {
        #expect(Self.midnightUTC(2019, 1, 1).releaseYear == 2019)
        #expect(Self.midnightUTC(2018, 12, 31).releaseYear == 2018)
    }
}
