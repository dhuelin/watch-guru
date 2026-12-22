import Foundation
import Observation
import WatchGuruAPI

/// Which kinds of viewing the timeline is showing.
enum HistoryType: String, CaseIterable, Identifiable {
    case all
    case films
    case series

    var id: String { rawValue }

    /// The segmented control's title for this filter.
    ///
    /// Looked up rather than returned as a literal. `Text` localises a literal
    /// it is handed directly, but not a `String` that arrives in a variable —
    /// and this one arrives in a variable, so for as long as it was a plain
    /// literal the filter stayed English in every language. Android localised
    /// these from the start, so it was also the two apps disagreeing.
    var label: String {
        switch self {
        case .all: String(localized: "Everything")
        case .films: String(localized: "Films")
        case .series: String(localized: "Series")
        }
    }

    var api: WatchHistoryControllerAPI.ModelType_getHistory? {
        switch self {
        case .all: nil
        case .films: .movie
        case .series: .tvSeries
        }
    }
}

/// The span of days the timeline is scoped to; both bounds inclusive, either
/// one absent meaning "no bound that way".
struct DateRange: Equatable {

    var from: Date?
    var to: Date?

    static let anyTime = DateRange(from: nil, to: nil)

    var isAnyTime: Bool { from == nil && to == nil }

    /// What the filter chip says. An end alone is a bound too: "everything up
    /// to March" is a question people ask.
    /// Looked up, not returned as a literal. This goes to `Label` in a
    /// variable, and only a literal handed straight to a view is localised —
    /// so as plain literals these three stayed English in every language while
    /// Android localised all three. Same mistake as `HistoryType.label` and
    /// the search badge, in the same file, found one sweep later.
    ///
    /// The two-date case has no copy in it at all: two formatted dates and an
    /// en dash, both sides already locale-formatted, so there is nothing to
    /// translate and no key for it.
    var label: String {
        switch (from, to) {
        case (nil, nil): String(localized: "Any time")
        case (let from?, let to?):
            "\(from.formatted(date: .abbreviated, time: .omitted)) – "
                + "\(to.formatted(date: .abbreviated, time: .omitted))"
        case (let from?, nil):
            String(localized: "Since \(from.formatted(date: .abbreviated, time: .omitted))")
        case (nil, let to?):
            String(localized: "Until \(to.formatted(date: .abbreviated, time: .omitted))")
        }
    }
}

/// The user's viewing history, and the place mistakes get corrected.
///
/// Backed by the append-only watch-event log, which is the real record of what
/// happened — the library and per-episode state are derived from it. That is
/// also why editing goes to the server rather than being applied here: moving a
/// date changes what those derived rows should say, and two answers to that
/// question is one too many.
///
/// Filtering is a fresh request rather than a filter over what is already
/// loaded. The list is paged, so filtering a page would search the last fifty
/// viewings and call it a search of the history.
@Observable
@MainActor
final class HistoryModel {

    private(set) var state: ViewState<[WatchEventResponse]> = .loading
    private(set) var services: [StreamingServiceResponse] = []

    var query = ""
    var type: HistoryType = .all
    var serviceId: Int64?

    /// The days the timeline is scoped to, both bounds inclusive.
    ///
    /// Dates rather than instants all the way down: the user picks days, the
    /// API takes days, and the server turns the last one into the instant that
    /// ends it in their own zone. Converting here would put that arithmetic in
    /// three places, each free to disagree about what "the 14th" means.
    var range = DateRange.anyTime

    private let client: WatchGuruClient

    init(client: WatchGuruClient) {
        self.client = client
    }

    func load() async {
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }

        do {
            let events = try await client.history(
                from: range.from, to: range.to,
                type: type.api, serviceId: serviceId, query: query)
            state = events.isEmpty ? .empty : .content(events)
        } catch {
            state = .failed(error)
        }
    }

    /// The services, for the filter row and the editor's picker.
    func loadServices() async {
        guard services.isEmpty else { return }
        do {
            let all = try await client.streamingServices()
            services = all.sorted { $0.name < $1.name }
        } catch {
            // A missing picker is a smaller problem than an error over the
            // history itself, which loaded fine.
            services = []
        }
    }

    /// Corrects one entry.
    ///
    /// Reloads rather than patching the row in place: moving a date can move
    /// the entry into a different day and change which viewing counts as the
    /// rewatch. Both are the server's arithmetic, and guessing at them here
    /// would show something that disagrees with the next refresh.
    func edit(_ event: WatchEventResponse, watchedAt: Date?, serviceId: Int64?) async {
        do {
            _ = try await client.updateWatchEvent(
                eventId: event.id, watchedAt: watchedAt, serviceId: serviceId)
            await load()
        } catch {
            // The list is unchanged, so there is nothing to roll back; the next
            // load will still show the old value, which is the truth.
        }
    }

    /// Deletes one entry, optimistically.
    ///
    /// The row goes immediately and comes back if the call fails. Deleting the
    /// last entry for an episode also makes that episode unwatched again —
    /// handled server-side, so the reload is what surfaces it rather than
    /// anything guessed here.
    func delete(_ event: WatchEventResponse) async {
        guard let before = state.value else { return }
        state = .content(before.filter { $0.id != event.id })

        do {
            try await client.deleteWatchEvent(eventId: event.id)
            UsageAnalytics.log(event.episodeId == nil ? .filmUnwatched : .episodeUnwatched)
            // Re-read: removing an event can change derived state this list
            // does not show, and a stale list would disagree with the library.
            await load()
        } catch {
            state = .content(before)
        }
    }

    /// Grouped by day, newest first — "what did I watch last October" is the
    /// question this screen exists to answer. The grouping itself lives in
    /// `HistoryDays`, where it is tested.
    var days: [HistoryDays.Day] {
        HistoryDays.group(state.value ?? [])
    }
}
