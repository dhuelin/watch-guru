import Foundation

/// Between the days the server names and the days the phone counts.
///
/// The server's days (air dates, release dates, the ends of a range) are
/// Gregorian and arrive as midnight UTC. The phone may be west of Greenwich,
/// where that is the evening before, and may count its years another way: in
/// the Buddhist calendar, which iPhones sold in Thailand start with, 2026 is
/// 2569. Its year, month and day are therefore never handed to a Gregorian
/// calendar, nor the other way round.
extension Calendar {

    /// The server's: Gregorian, in UTC.
    static let server: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        return calendar
    }()

    /// The Gregorian calendar where this one is: the same days, numbered as
    /// the server numbers them.
    var gregorian: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        return calendar
    }

    /// The start, on this calendar, of a day the server sent.
    func startOfDay(fromServer date: Date) -> Date {
        let parts = Calendar.server.dateComponents([.year, .month, .day], from: date)
        return gregorian.date(from: parts).map { startOfDay(for: $0) } ?? date
    }
}

extension Date {

    /// The year of a release date the server sent: 2019 for a film out on
    /// 1 January 2019, in Los Angeles as in Bangkok.
    var releaseYear: Int { Calendar.server.component(.year, from: self) }
}
