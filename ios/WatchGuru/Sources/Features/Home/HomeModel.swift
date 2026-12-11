import Foundation
import Observation
import WatchGuruAPI

@Observable
@MainActor
final class HomeModel {

    private(set) var state: ViewState<[UpNextResponse]> = .loading
    /// Title ids with a mark in flight, so one card can be busy without the rest.
    private(set) var marking: Set<Int64> = []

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

    func load() async {
        loadGeneration += 1
        let generation = loadGeneration
        let previous = state.value
        if let previous {
            state = .refreshing(previous)
        } else {
            state = .loading
        }

        do {
            let entries = try await offline.upNext()
            guard generation == loadGeneration else { return }
            state = entries.isEmpty ? .empty : .content(entries)
        } catch {
            guard generation == loadGeneration else { return }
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

    /// Marks the shown episode watched and advances the card.
    ///
    /// The point of this screen: record an episode without navigating anywhere.
    /// Progress is re-read afterwards rather than guessed, because the server
    /// decides what "next" is and the card must not claim otherwise.
    func markWatched(_ entry: UpNextResponse) async {
        guard !marking.contains(entry.titleId) else { return }

        marking.insert(entry.titleId)
        defer { marking.remove(entry.titleId) }

        let written = await offline.markEpisodeWatched(episodeId: entry.nextEpisodeId, titleId: entry.titleId)
        if case .failed = written { return }
        // Queued counts too: the mark will reach the server, and so will the
        // unmark, after it, since the queue keeps order.
        let offline = offline
        let episodeId = entry.nextEpisodeId
        undo?.offer(UndoMessages.marked(entry.nextEpisodeCode, of: entry.primaryTitle)) {
            _ = await offline.unmarkEpisode(episodeId: episodeId)
        }
        if written == .sent {
            onWatched?()
            await load()
        }
    }
}
