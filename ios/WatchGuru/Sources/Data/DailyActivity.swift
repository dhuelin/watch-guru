import Foundation
import WatchGuruAPI

/// The activity grid on Stats: the last 26 weeks, one cell a day, a column a
/// week, darker where more was watched.
///
/// Pure arithmetic over `WatchStats.byDay`, kept out of the view so it can be
/// tested: which day lands in which cell is exactly the kind of thing that is
/// off by one without anybody noticing.
enum DailyActivity {

    /// Columns in the grid. 26 weeks is the server's window too.
    static let weeks = 26

    struct Cell: Hashable {
        /// Gregorian year, month and day. Nil for the days after today in the
        /// current week, which are drawn empty rather than as "nothing
        /// watched".
        let day: DateComponents?
        let minutes: Int64
        /// 0 for nothing, then 1 to 3 by how much compared with the busiest day.
        let level: Int
    }

    /// The grid as columns of seven, oldest week first, each column starting
    /// on the calendar's first weekday.
    ///
    /// - Parameters:
    ///   - byDay: days with a viewing; their dates are calendar days sent as
    ///     midnight UTC, so they are read in UTC, not the phone's zone
    ///   - today: the phone's today, in `calendar`
    static func columns(byDay: [DayBucket], today: Date, calendar: Calendar) -> [[Cell]] {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC")! // not copy

        var minutesByDay: [DateComponents: Int64] = [:]
        for bucket in byDay {
            let parts = utc.dateComponents([.year, .month, .day], from: bucket.date)
            minutesByDay[parts, default: 0] += bucket.minutes
        }
        let peak = max(minutesByDay.values.max() ?? 0, 1)

        // Lookups are keyed by Gregorian year/month/day in the phone's zone:
        // `calendar` may be Buddhist or Japanese, whose years would never
        // match the API's. It still decides where weeks start.
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = calendar.timeZone

        let startOfToday = calendar.startOfDay(for: today)
        // Back to the first weekday of this week, then 25 more weeks.
        let weekday = calendar.component(.weekday, from: startOfToday)
        let intoWeek = (weekday - calendar.firstWeekday + 7) % 7
        guard let thisWeek = calendar.date(byAdding: .day, value: -intoWeek, to: startOfToday),
              let first = calendar.date(byAdding: .day, value: -7 * (weeks - 1), to: thisWeek)
        else { return [] }

        return (0..<weeks).map { week in
            (0..<7).map { offset in
                guard let date = calendar.date(byAdding: .day, value: week * 7 + offset, to: first),
                      date <= startOfToday
                else { return Cell(day: nil, minutes: 0, level: 0) }
                let parts = gregorian.dateComponents([.year, .month, .day], from: date)
                let minutes = minutesByDay[parts] ?? 0
                return Cell(day: parts, minutes: minutes, level: level(minutes, peak: peak))
            }
        }
    }

    /// Thirds of the busiest day, so a single long binge does not make every
    /// other day look like nothing.
    static func level(_ minutes: Int64, peak: Int64) -> Int {
        guard minutes > 0 else { return 0 }
        let share = Double(minutes) / Double(peak)
        return share > 2.0 / 3.0 ? 3 : share > 1.0 / 3.0 ? 2 : 1
    }

    /// How many of the grid's days had any viewing, for the spoken summary.
    static func activeDays(_ columns: [[Cell]]) -> Int {
        columns.joined().filter { $0.minutes > 0 }.count
    }

    /// How many of the grid's days are real days (not after today).
    static func totalDays(_ columns: [[Cell]]) -> Int {
        columns.joined().filter { $0.day != nil }.count
    }
}
