import Foundation
import Observation
import WatchGuruAPI

@Observable
@MainActor
final class HomeModel {

    private(set) var state: ViewState<[UpNextResponse]> = .loading
    /// Title ids with a mark in flight, so one card can be busy without the rest.
    private(set) var marking: Set<Int64> = []

    /// Last month in one card (#257), early in a month only; nil otherwise,
    /// once dismissed, or when nothing was watched.
    private(set) var wrap: MonthlyWrapResponse?

    private let client: WatchGuruClient
    private let offline: OfflineClient
    /// Called after a mark the server accepted, so other screens can catch up.
    var onWatched: (() -> Void)?
    /// Where a mark offers its undo (#224). Nil in previews.
    var undo: UndoCenter?

    init(client: WatchGuruClient, offline: OfflineClient) {
        self.client = client
        self.offline = offline
    }

    /// Counts loads, so only the newest one may change what is shown. Up
    /// Next reloads from many places (a quiet timer, coming back to the app,
    /// a mark anywhere, a pull), and an older answer landing last would offer
    /// an episode that was just marked: the accidental rewatch again.
    private var loadGeneration = 0

    /// Up Next has answered, with nothing: also while it is asked again.
    var nothingOnTheGo: Bool {
        if case .empty = state { return true }
        return state.value?.isEmpty == true
    }

    /// Up Next is being read again, with what it had still on screen.
    var isReading: Bool {
        if case .refreshing = state { return true }
        return false
    }

    /// - Parameter quiet: leaves an empty Up Next as it is until the answer
    ///   is there.
    func load(quiet: Bool = true) async {
        loadGeneration += 1
        let generation = loadGeneration
        let before = state
        // The empty screen stays while it is read again, as the cards do: it
        // has a shelf to scroll and a sheet to open (#416), and this runs on
        // its own every few minutes.
        let previous = nothingOnTheGo ? (quiet ? [] : nil) : state.value
        if let previous {
            state = .refreshing(previous)
        } else {
            state = .loading
        }

        do {
            let offline = offline
            let entries = previous == nil
                ? try await FirstLoad.retrying { () async throws(APIFailure) in try await offline.upNext() }
                : try await offline.upNext()
            guard generation == loadGeneration else { return }
            state = entries.isEmpty ? .empty : .content(entries)
        } catch {
            guard generation == loadGeneration else { return }
            // Cut short, not failed (#298): the task that asked went away
            // (the screen left, or the app went inactive for a moment at
            // launch). The request ends as "cancelled", which is nothing to
            // tell anyone; the next load is coming, and the screen asks again
            // when it reappears without content.
            if Task.isCancelled {
                // What was there before: cards, the empty message or the
                // error. Never refreshing, which would leave a spinner on.
                if let previous {
                    state = .content(previous)
                } else {
                    // After the taste setup what was there is not true any
                    // more: still to be read, which it is when the screen
                    // is back.
                    state = quiet ? before : .loading
                }
                return
            }
            // A failed refresh keeps the cards on screen: this also runs
            // quietly every few minutes, and a blip on the network must not
            // swap Up Next for an error page.
            if let previous {
                state = .content(previous)
            } else {
                state = .failed(error)
            }
        }
    }

    /// Fetches last month's wrap in the first week of a month, unless that
    /// month's card was dismissed. A failed fetch keeps what is shown: the
    /// card is a bonus, not the screen.
    /// - Parameter dismissed: read after the fetch, so a card hidden while
    ///   it was on the way stays hidden.
    func loadWrap(dismissed: @MainActor () -> String, today: Date = .now, calendar: Calendar = .current) async {
        guard MonthlyWrapCard.isShown(on: today, calendar: calendar) else {
            wrap = nil
            return
        }
        guard let fetched = try? await client.monthlyWrap() else { return }
        // The server goes by the account's time zone, the card by this
        // phone's calendar: show it only when both mean the same month.
        let shown = fetched.titles > 0
            && MonthlyWrapCard.key(fetched) == MonthlyWrapCard.previousMonthKey(today, calendar: calendar)
            && MonthlyWrapCard.key(fetched) != dismissed()
        wrap = shown ? fetched : nil
    }

    func dismissWrap() {
        wrap = nil
    }

    /// Marks the shown episode watched and advances the card.
    ///
    /// The point of this screen: record an episode without navigating anywhere.
    /// Progress is re-read afterwards rather than guessed, because the server
    /// decides what "next" is and the card must not claim otherwise.
    /// - Parameter source: a button on Up Next, or a swipe on its row.
    func markWatched(_ entry: UpNextResponse, source: UsageAnalytics.EpisodeSource = .upNext) async {
        guard !marking.contains(entry.titleId) else { return }

        marking.insert(entry.titleId)
        defer { marking.remove(entry.titleId) }

        let written = await offline.markEpisodeWatched(
            episodeId: entry.nextEpisodeId, titleId: entry.titleId, source: source)
        if case .failed = written { return }
        // Queued counts too: the mark will reach the server, and the undo
        // flushes the queue first so the unmark lands after it.
        let offline = offline
        let episodeId = entry.nextEpisodeId
        undo?.offer(UndoMessages.marked(entry.nextEpisodeCode, of: entry.primaryTitle)) {
            await offline.unmark([episodeId])
        }
        switch written {
        case .sent:
            onWatched?()
            await load()
        case .queued:
            // The card goes (#412): one that stayed was tapped again and
            // became a rewatch. Taken from what is on screen rather than by
            // a reload, which asks the network first and, on the connection
            // that has just failed, takes its time; later reloads leave the
            // episode out for as long as its mark waits. The card comes back
            // with the next episode once the mark has been sent.
            if let shown = state.value {
                let left = shown.filter { $0.nextEpisodeId != entry.nextEpisodeId }
                state = left.isEmpty ? .empty : .content(left)
            }
        case .failed:
            break
        }
    }
}
