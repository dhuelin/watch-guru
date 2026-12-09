import Foundation
import Observation
import WatchGuruAPI

/// How Coming up is laid out. Remembered per device.
enum ComingUpLayout: String, CaseIterable, Identifiable {
    case list
    case week
    case month

    static let storageKey = "comingUp.layout"

    var id: Self { self }

    var title: LocalizedStringResource {
        switch self {
        case .list: "List"
        case .week: "Week"
        case .month: "Month"
        }
    }

    var symbol: String {
        switch self {
        case .list: "list.bullet"
        case .week: "calendar.day.timeline.left"
        case .month: "calendar"
        }
    }
}

/// One episode on the calendar, with the day it airs as a day of the user's
/// own calendar.
///
/// The server sends a bare date, which the generated client turns into
/// midnight UTC. Read in a zone west of Greenwich that is the evening before,
/// so the day is rebuilt from its UTC components here, once, and everything
/// downstream works in local days.
struct ComingUpEntry: Identifiable, Hashable {
    let response: ComingUpResponse
    let day: Date

    var id: Int64 { response.episodeId }

    init(_ response: ComingUpResponse, calendar: Calendar = .current) {
        self.response = response
        self.day = Self.localDay(fromUTCMidnight: response.airDate, calendar: calendar)
    }

    nonisolated static func localDay(fromUTCMidnight date: Date, calendar: Calendar = .current) -> Date {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        let parts = utc.dateComponents([.year, .month, .day], from: date)
        return calendar.date(from: parts).map { calendar.startOfDay(for: $0) } ?? date
    }

    var episodeLine: String {
        response.episodeName.map { "\(response.code) · \($0)" } ?? response.code
    }
}

@Observable
@MainActor
final class ComingUpModel {

    /// The longest window the server serves in one go.
    static let windowDays = 200

    private(set) var state: ViewState<[ComingUpEntry]> = .loading
    /// The days the loaded window covers. Week and month paging stop at its
    /// edges, so nothing shows as empty that was simply never asked for.
    private(set) var window: ClosedRange<Date>
    /// Episodes by local day, for the week strip's and month grid's dots.
    private(set) var byDay: [Date: [ComingUpEntry]] = [:]

    private let client: WatchGuruClient
    private let calendar: Calendar

    init(client: WatchGuruClient, calendar: Calendar = .current, now: Date = .now) {
        self.client = client
        self.calendar = calendar
        self.window = Self.window(around: now, calendar: calendar)
    }

    var today: Date { calendar.startOfDay(for: .now) }

    func load() async {
        window = Self.window(around: .now, calendar: calendar)
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }
        do {
            let entries = try await client.comingUp(from: window.lowerBound, to: window.upperBound)
                .map { ComingUpEntry($0, calendar: calendar) }
            byDay = Dictionary(grouping: entries, by: \.day)
            // Content even when empty: the week and month views still draw
            // their calendar, and say there is nothing on it.
            state = .content(entries)
        } catch {
            state = .failed(error)
        }
    }

    func entries(on day: Date) -> [ComingUpEntry] {
        byDay[calendar.startOfDay(for: day)] ?? []
    }

    /// From the start of the week that holds the first of this month, so the
    /// month grid's leading days and this week's past days have their dots
    /// too, to as far ahead as the server allows.
    nonisolated static func window(around now: Date, calendar: Calendar) -> ClosedRange<Date> {
        let today = calendar.startOfDay(for: now)
        let monthStart = calendar.dateInterval(of: .month, for: today)?.start ?? today
        let start = calendar.dateInterval(of: .weekOfYear, for: monthStart)?.start ?? monthStart
        let end = calendar.date(byAdding: .day, value: windowDays - 1, to: start) ?? today
        return start...end
    }
}
