import Foundation
import Observation
import WatchGuruAPI

/// Which kinds of viewing the timeline is showing.
enum HistoryType: String, CaseIterable, Identifiable {
    case all
    case films
    case series

    var id: String { rawValue }

    /// The chip's title for this filter.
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
    /// Looked up, not returned as a literal. This goes to `Text` in a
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
///
/// The list arrives a page at a time, the next as its last rows come into
/// view (#408); `HistoryPages` keeps count.
@Observable
@MainActor
final class HistoryModel {

    private(set) var state: ViewState<[WatchEventResponse]> = .loading

    /// The rows on screen grouped by day, newest first: "what did I watch
    /// last October" is the question this screen exists to answer. Grouped
    /// once when the rows are set, not each time the list is drawn; the
    /// grouping itself lives in `HistoryDays`, where it is tested.
    private(set) var days: [HistoryDays.Day] = []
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

    /// What the foot of the list shows: nothing, a spinner or a retry.
    var end: ListEnd { pages.end }

    /// Counts the times the rows were set. A row near the end that is still
    /// on screen then asks for the next page again: nothing would come into
    /// view to ask.
    private(set) var settled = 0

    /// Where a delete offers its undo, and a refused one says so.
    @ObservationIgnored var undo: UndoCenter?
    /// Run after a delete went through: the episode may be unwatched again.
    @ObservationIgnored var onDeleted: (() -> Void)?

    /// The latest correction of each part of each entry.
    @ObservationIgnored private var corrections: [CorrectedPart: UUID] = [:]

    private enum CorrectedPart: Hashable {
        case date(Int64), service(Int64), review(Int64)
    }

    private let client: WatchGuruClient
    private let pages = HistoryPages()

    /// The last few rows; drawing one of them asks for the next page.
    @ObservationIgnored private var nearTheEnd = Set<Int64>()

    init(client: WatchGuruClient) {
        self.client = client
    }

    /// What the rows were last asked for with, nil when that failed: the same
    /// words are then worth asking for again.
    @ObservationIgnored private var askedFor: Filters?

    private struct Filters: Equatable {
        var words: String
        var type: HistoryType
        var serviceId: Int64?
        var range: DateRange
    }

    /// What is searched for, as the client sends it: a space typed after a
    /// word is no other search.
    private var words: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// Asks again when the words in the search box are not the ones the rows
    /// were asked for with.
    func search() async {
        guard words != askedFor?.words else { return }
        await load()
    }

    /// The first page, as the filters stand now: opening, a pull, a filter.
    /// A pull that fails keeps the list.
    func load() async {
        let filters = Filters(words: words, type: type, serviceId: serviceId, range: range)
        let sameFilters = filters == askedFor
        askedFor = filters
        isNarrowed = !words.isEmpty || type != .all || serviceId != nil || !range.isAnyTime
        if isNarrowed { hasBeenNarrowed = true }
        refreshing()
        show(sameFilters ? await pages.refresh(asked()) : await pages.first(asked()))
    }

    /// The rows were asked for with a filter on: then an empty list says
    /// nothing about the history. Not the filters as they stand, which run
    /// ahead of the list while a search is typed.
    private(set) var isNarrowed = false
    /// A filter has been used here. From then on the filters stay on screen
    /// whatever they leave (#416).
    private(set) var hasBeenNarrowed = false

    /// Every filter off, from the message that nothing matches.
    func showAll() async {
        query = ""
        type = .all
        serviceId = nil
        range = .anyTime
        await load()
    }

    /// The same rows again, as far down as they are loaded, after one of
    /// them was changed. If it fails the list stays: the change itself went
    /// through, and an error page would take the place in the list with it.
    /// Only when it overtook the first page of other filters is there no
    /// list to keep: it is that first page then, and fails as one.
    private func reload() async {
        refreshing()
        show(await pages.again())
    }

    /// The next page, as the last rows come into view; `retry` is the button
    /// under a page that failed.
    func loadMore(retry: Bool = false) async {
        guard case .content = state else { return }
        if await pages.more(retry: retry), case .content = state { publish() }
    }

    /// Whether drawing this row should ask for the next page.
    func nearsTheEnd(_ event: WatchEventResponse) -> Bool {
        nearTheEnd.contains(event.id)
    }

    private func refreshing() {
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }
    }

    private func show(_ loaded: HistoryPages.Loaded) {
        switch loaded {
        case .done: publish()
        // A refresh or a reload that failed left its list, which stays. The
        // first page of other filters left none.
        case .failed(let failure):
            if pages.isLoaded { publish() } else {
                askedFor = nil
                state = .failed(failure)
            }
        // A newer load owns the screen.
        case .replaced: break
        }
    }

    /// The loaded rows, without those being deleted.
    private func publish() {
        let rows = pages.shown
        days = HistoryDays.group(rows)
        // The last rows as they are drawn: the rows sit in their days, not
        // in the order they arrived.
        nearTheEnd = HistoryDays.lastDrawn(days, HistoryPages.ahead)
        state = rows.isEmpty ? .empty : .content(rows)
        settled += 1
    }

    /// One page of the history as it is filtered at this moment.
    private func asked() -> HistoryPages.Fetch {
        let client = client
        let range = range
        let kind = type.api
        let serviceId = serviceId
        let query = query
        return { after, size in
            // Typed, as a plain `do` inside a closure catches `any Error`.
            do throws(APIFailure) {
                return .success(try await client.history(
                    after: after, size: size,
                    from: range.from, to: range.to,
                    type: kind, serviceId: serviceId, query: query))
            } catch {
                return .failure(error)
            }
        }
    }

    /// The services, for the filter row and the editor's picker: with every
    /// one that is in the history itself, wherever it is sold (#550).
    func loadServices() async {
        do {
            // A to Z: both pickers search, and a name is what is looked for.
            services = MyServices.alphabetical(try await client.streamingServices(withHistory: true))
        } catch {
            // The list from before stays: a missing picker is a smaller
            // problem than an error over the history itself.
        }
    }

    /// Corrects one entry.
    ///
    /// The server's answer goes into the row at once, and the list is read
    /// again after it: moving a date can change which viewing counts as the
    /// rewatch. That is the server's arithmetic, and guessing at it here would
    /// show something that disagrees with the next refresh.
    ///
    /// Only what changed is handed in; `review` replaces rating, mood and note
    /// together. A refusal says so and can be tried again: a note that was
    /// typed must not go without a word (#456). Trying again repeats both
    /// writes, which does no harm.
    func edit(
        _ event: WatchEventResponse, watchedAt: Date? = nil, serviceId: Int64? = nil, review: ReviewWatch? = nil
    ) async {
        let asked = UUID()
        if watchedAt != nil { corrections[.date(event.id)] = asked }
        if serviceId != nil { corrections[.service(event.id)] = asked }
        if review != nil { corrections[.review(event.id)] = asked }
        var failure: APIFailure?
        if watchedAt != nil || serviceId != nil {
            do {
                pages.correct(try await client.updateWatchEvent(
                    eventId: event.id, watchedAt: watchedAt, serviceId: serviceId))
                republish()
            } catch {
                failure = error
            }
        }
        if failure == nil, let review {
            do {
                pages.correct(try await client.reviewWatchEvent(eventId: event.id, review))
                republish()
            } catch {
                failure = error
            }
        }
        // Signed out meanwhile: nothing to tell whoever comes next.
        if let failure, failure != .unauthorised {
            undo?.refused(nil) { [self] in
                // What was corrected again since is left out.
                let date = corrections[.date(event.id)] == asked ? watchedAt : nil
                let service = corrections[.service(event.id)] == asked ? serviceId : nil
                let said = corrections[.review(event.id)] == asked ? review : nil
                guard date != nil || service != nil || said != nil else { return }
                await edit(event, watchedAt: date, serviceId: service, review: said)
            }
        }
        // Also after a refusal: the date may have gone through before it.
        await reload()
    }

    /// Deletes one entry, with a chance to take it back (#457).
    ///
    /// The row goes at once. The server is told when the banner has gone: a
    /// viewing carries a rating, a mood and a note, and nothing could bring
    /// those back once it is deleted there.
    func delete(_ event: WatchEventResponse) {
        guard state.value != nil else { return }
        // Hidden rather than taken out of the loaded rows: a page that
        // arrives meanwhile must not bring the row back, and a delete that is
        // undone or fails must find it where it was.
        pages.hide(event.id)
        publish()
        guard let undo else { return }
        undo.hold(
            String(localized: "Deleted \(event.primaryTitle) from your history"),
            then: {
                // Also when the app is being left, which is one of the ways
                // the banner goes.
                let done = BackgroundTime.begin(for: "history-delete") // not copy
                Task {
                    await self.send(event)
                    done()
                }
            },
            undo: { self.putBack(event) })
    }

    /// Tells the server. Deleting the last entry for an episode also makes
    /// that episode unwatched again — handled server-side, so the reload is
    /// what surfaces it rather than anything guessed here.
    private func send(_ event: WatchEventResponse) async {
        do {
            try await client.deleteWatchEvent(eventId: event.id)
            UsageAnalytics.log(event.episodeId == nil ? .filmUnwatched : .episodeUnwatched)
        } catch {
            // Gone already is what was asked for.
            if error != .notFound {
                putBack(event)
                // Signed out meanwhile: nothing to tell whoever comes next.
                guard error != .unauthorised else { return }
                undo?.refused(nil) { [self] in
                    pages.hide(event.id)
                    republish()
                    await send(event)
                }
                return
            }
        }
        onDeleted?()
        // Re-read: removing an event can change derived state this list does
        // not show, and a stale list would disagree with the library. The row
        // stays hidden; it is gone on the server.
        await reload()
    }

    private func putBack(_ event: WatchEventResponse) {
        pages.unhide(event.id)
        republish()
    }

    private func republish() {
        switch state {
        case .content, .refreshing, .empty: publish()
        // Not over an error page, and a first load shows the row itself.
        case .loading, .failed: break
        }
    }
}
