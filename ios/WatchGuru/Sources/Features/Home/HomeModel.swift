import Foundation
import Observation
import WatchGuruAPI

@Observable
@MainActor
final class HomeModel {

    private(set) var state: ViewState<[UpNextResponse]> = .loading
    /// The episodes being marked, so one card can be done without the rest.
    ///
    /// By episode, not by series: the moment the reload brings the next one
    /// the card is ready for it, and until then it is not (#414). A card
    /// that was live again on the episode just marked took a second tap for
    /// a rewatch.
    private(set) var marking: Set<Int64> = []
    /// Those of ``marking`` that the server has: the next list to land knows
    /// about them.
    @ObservationIgnored private var marked: Set<Int64> = []

    /// Series put on hold or dropped here (#458), by title, until the server
    /// or the queue knows: no list that lands meanwhile brings them back.
    @ObservationIgnored private var offList: Set<Int64> = []

    /// Last month in one card (#257), early in a month only; nil otherwise,
    /// once dismissed, or when nothing was watched.
    private(set) var wrap: MonthlyWrapResponse?

    /// How often a series was watched to its last aired episode from here and
    /// left so: a moment to ask for a rating of the app (#430).
    private(set) var seriesFinished = 0

    private let client: WatchGuruClient
    private let offline: OfflineClient
    /// Called after a mark the server accepted, so other screens can catch up.
    var onWatched: (() -> Void)?
    /// Where a mark offers its undo (#224). Nil in previews.
    var undo: UndoCenter?

    private let patience: Duration

    /// - Parameter patience: how long a first load may take before Up Next
    ///   shows as it was last seen.
    init(client: WatchGuruClient, offline: OfflineClient, patience: Duration = FirstLoad.keptCopyAfter) {
        self.client = client
        self.offline = offline
        self.patience = patience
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

    /// The cards are the copy from last time, shown while a load is slow or
    /// for want of a connection, and no answer has replaced them yet (#439).
    private var isKeptCopy = false

    /// Nothing is known yet, or only what was known last time: the screen
    /// asks when it is back.
    var wantsAnswer: Bool {
        if case .loading = state { return true }
        return isKeptCopy
    }

    /// - Parameter quiet: leaves an empty Up Next as it is until the answer
    ///   is there.
    func load(quiet: Bool = true) async {
        loadGeneration += 1
        let generation = loadGeneration
        let known = marked
        // Whichever load is the last one to start settles the marks made
        // before it, however it ends.
        defer {
            if generation == loadGeneration {
                marking.subtract(known)
                marked.subtract(known)
            }
        }
        let before = state
        // The empty screen stays while it is read again, as the cards do: it
        // has a shelf to scroll and a sheet to open (#416), and this runs on
        // its own every few minutes.
        let previous = nothingOnTheGo ? (quiet ? [] : nil) : state.value
        if let previous {
            state = .refreshing(previous)
        } else {
            state = .loading
            isKeptCopy = false
        }
        let meanwhile = previous == nil ? Task { await showKeptCopy(for: generation) } : nil
        defer { meanwhile?.cancel() }

        do {
            let offline = offline
            let read = previous == nil
                ? try await FirstLoad.retrying { () async throws(APIFailure) in try await offline.upNextRead() }
                : try await offline.upNextRead()
            guard generation == loadGeneration else { return }
            state = shown(read.rows)
            isKeptCopy = read.isKeptCopy
        } catch {
            guard generation == loadGeneration else { return }
            // What was there before, or the copy that came up meanwhile, also
            // when its last card has been dealt with since.
            let cards = previous ?? (isKeptCopy ? state.value ?? [] : nil)
            // Cut short, not failed (#298): the task that asked went away
            // (the screen left, or the app went inactive for a moment at
            // launch). The request ends as "cancelled", which is nothing to
            // tell anyone; the next load is coming, and the screen asks again
            // when it reappears without content.
            if Task.isCancelled {
                // What was there before: cards, the empty message or the
                // error. Never refreshing, which would leave a spinner on.
                if let cards {
                    state = shown(cards, without: known)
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
            // swap Up Next for an error page. Without those marked since: a
            // card that was live again on one of them would be tapped again.
            if let cards {
                state = shown(cards, without: known)
            } else {
                state = .failed(error)
            }
        }
    }

    /// Up Next as it was last seen, once a first load has taken too long.
    private func showKeptCopy(for generation: Int) async {
        try? await Task.sleep(for: patience)
        guard !Task.isCancelled, let read = await offline.keptUpNext() else { return }
        let kept = read.filter { !offList.contains($0.titleId) }
        guard !kept.isEmpty else { return }
        // The answer, or another load, may have come meanwhile.
        guard !Task.isCancelled, generation == loadGeneration, case .loading = state else { return }
        state = .refreshing(kept)
        isKeptCopy = true
    }

    private func shown(_ entries: [UpNextResponse], without marked: Set<Int64> = []) -> ViewState<[UpNextResponse]> {
        let left = entries.filter { !marked.contains($0.nextEpisodeId) && !offList.contains($0.titleId) }
        return left.isEmpty ? .empty : .content(left)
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
    /// decides what "next" is and the card must not claim otherwise. The tick
    /// itself shows with the tap (``marking``) and stays until then.
    /// - Parameter source: a button on Up Next, or a swipe on its row.
    func markWatched(_ entry: UpNextResponse, source: UsageAnalytics.EpisodeSource = .upNext) async {
        let episodeId = entry.nextEpisodeId
        guard !marking.contains(episodeId) else { return }
        marking.insert(episodeId)

        let written = await offline.markEpisodeWatched(
            episodeId: episodeId, titleId: entry.titleId, source: source)
        if case .failed(let failure) = written {
            marking.remove(episodeId)
            // Signed out meanwhile: nothing to tell whoever comes next.
            guard failure != .unauthorised else { return }
            undo?.refused(entry.nextEpisodeCode, of: entry.primaryTitle) { [weak self] in
                // Only while the card still offers it: it may be watched by now.
                guard let self,
                      self.state.value?.contains(where: { $0.nextEpisodeId == episodeId }) == true else { return }
                await self.markWatched(entry, source: source)
            }
            return
        }
        // Queued counts too: the mark will reach the server, and the undo
        // flushes the queue first so the unmark lands after it.
        let offline = offline
        // Not while it waits for a connection, where nothing could be shown.
        let finished = written == .sent && entry.watchedEpisodes + 1 == entry.airedEpisodes
        let message = finished
            ? UndoMessages.caughtUp(entry.nextEpisodeCode, of: entry.primaryTitle)
            : UndoMessages.marked(entry.nextEpisodeCode, of: entry.primaryTitle)
        undo?.offer(message, kept: { [weak self] in
            if finished { self?.seriesFinished += 1 }
        }) {
            await offline.unmark([episodeId])
        }
        if written == .sent {
            marked.insert(episodeId)
            onWatched?()
            await load()
            return
        }
        // Queued. The card goes (#412): one that stayed was tapped again and
        // became a rewatch. Taken from what is on screen rather than by a
        // reload, which asks the network first and, on the connection that
        // has just failed, takes its time; later reloads leave the episode
        // out for as long as its mark waits. The card comes back with the
        // next episode once the mark has been sent.
        if let shown = state.value { state = self.shown(shown, without: [episodeId]) }
        marking.remove(episodeId)
    }

    /// Takes a series off Up Next: on hold, or dropped (#458).
    ///
    /// The card goes with the tap, and Undo puts it back as Watching, also
    /// one that was Watched with a new episode out: setting Watched would
    /// tick that episode.
    func setAside(_ entry: UpNextResponse, as status: UpdateWatchlistItem.Status) async {
        let titleId = entry.titleId
        guard let itemId = entry.libraryItemId, offList.insert(titleId).inserted else { return }
        let place = state.value?.firstIndex { $0.titleId == titleId } ?? 0
        if let cards = state.value { state = shown(cards) }

        // This one included.
        let asked = offline.statusChoices.count(of: itemId) + 1
        let written = await offline.takeOffUpNext(itemId: itemId, titleId: titleId, status)
        if case .failed(let failure) = written {
            offList.remove(titleId)
            // Signed out meanwhile: nothing to tell whoever comes next.
            guard failure != .unauthorised else { return }
            // Back at once: the list may not load either.
            if var cards = state.value ?? (nothingOnTheGo ? [] : nil),
               !cards.contains(where: { $0.titleId == titleId }) {
                cards.insert(entry, at: min(place, cards.count))
                state = shown(cards)
            }
            undo?.refused(nil) { [weak self] in
                // Only while it is still listed, and not over a status chosen
                // since on another screen, which this list may not show yet.
                guard let self, self.offline.statusChoices.count(of: itemId) == asked,
                      self.state.value?.contains(where: { $0.titleId == titleId }) == true else { return }
                await self.setAside(entry, as: status)
            }
            await load()
            return
        }
        let offline = offline
        undo?.offer(
            UndoMessages.setAside(entry.primaryTitle, as: status),
            action: UndoMessages.setAsideAction(status)
        ) { [weak self] in
            // Not over a status chosen since, on whatever screen (#415):
            // shake still offers this long after the banner has gone.
            guard offline.statusChoices.count(of: itemId) == asked else { return false }
            self?.offList.remove(titleId)
            let back = await offline.updateLibraryItem(itemId: itemId, UpdateWatchlistItem(status: .watching))
            if case .failed = back { return false }
            return true
        }
        // The Library shows the new status; while the change waits, the
        // offline client leaves the series out by itself.
        if written == .sent {
            onWatched?()
            await load()
        }
        offList.remove(titleId)
    }
}
