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

/// One row of the calendar: a series' episodes airing on one day.
///
/// Usually one episode. A whole season dropped at once is one row, "S02E01–E08
/// · 8 episodes", rather than eight rows saying the same thing, the way the
/// tracking apps people already use show it.
///
/// The server sends a bare date, which the generated client turns into
/// midnight UTC. Read in a zone west of Greenwich that is the evening before,
/// so the day is rebuilt from its UTC components here, once, and everything
/// downstream works in local days.
struct ComingUpEntry: Identifiable, Hashable {
    /// In broadcast order, never empty.
    let episodes: [ComingUpResponse]
    let day: Date

    var response: ComingUpResponse { episodes[0] }
    var id: Int64 { response.episodeId }

    /// The one badge the row carries: a premiere before a finale, since a
    /// dropped season holds both and the start is the news.
    var kind: ComingUpResponse.Kind {
        let order: [ComingUpResponse.Kind] = [.seriesPremiere, .seasonPremiere, .seasonFinale, .midSeasonFinale]
        return order.first { kind in episodes.contains { $0.kind == kind } } ?? .episode
    }

    /// Every episode on the row is in the watch history. False when the
    /// server is too old to say.
    var watched: Bool { episodes.allSatisfy { $0.watched == true } }

    var episodeLine: String {
        let first = EpisodePlace(season: response.seasonNumber, episode: response.episodeNumber)
        if episodes.count == 1 {
            return response.episodeName.map { "\(first.short) · \($0)" } ?? first.short
        }
        let last = episodes[episodes.count - 1]
        // "S2 E1–E8", or "S2 E9–S3 E2" across a season boundary.
        let range = first.range(to: EpisodePlace(season: last.seasonNumber, episode: last.episodeNumber))
        return "\(range) · " + String(localized: "\(episodes.count) episodes")
    }

    /// Groups the server's list, already in day order, into rows: one per
    /// series per day.
    static func rows(from responses: [ComingUpResponse], calendar: Calendar = .current) -> [ComingUpEntry] {
        var rows: [ComingUpEntry] = []
        var index: [String: Int] = [:]
        for response in responses {
            let day = localDay(fromUTCMidnight: response.airDate, calendar: calendar)
            let key = "\(response.titleId)|\(day.timeIntervalSinceReferenceDate)"
            if let at = index[key] {
                rows[at] = ComingUpEntry(episodes: rows[at].episodes + [response], day: day)
            } else {
                index[key] = rows.count
                rows.append(ComingUpEntry(episodes: [response], day: day))
            }
        }
        return rows
    }

    static func localDay(fromUTCMidnight date: Date, calendar: Calendar = .current) -> Date {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        let parts = utc.dateComponents([.year, .month, .day], from: date)
        return calendar.date(from: parts).map { calendar.startOfDay(for: $0) } ?? date
    }
}

@Observable
@MainActor
final class ComingUpModel {

    /// The longest window the server serves in one go.
    nonisolated static let windowDays = 200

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
            let responses = try await client.comingUp(from: window.lowerBound, to: window.upperBound)
            let entries = ComingUpEntry.rows(from: responses, calendar: calendar)
            byDay = Dictionary(grouping: entries, by: \.day)
            // Content even when empty: the week and month views still draw
            // their calendar, and say there is nothing on it.
            state = .content(entries)
        } catch {
            // Switching away mid-load cancels the request; that is not a
            // failure to show anyone.
            guard !Task.isCancelled else {
                if let current = state.value { state = .content(current) } else { state = .loading }
                return
            }
            // A failed refresh keeps what was on screen rather than replacing
            // a calendar with an error.
            if let current = state.value {
                state = .content(current)
            } else {
                state = .failed(error)
            }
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
