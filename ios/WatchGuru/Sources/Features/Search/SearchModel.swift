import Foundation
import SwiftUI
import Observation
import WatchGuruAPI

/// The minimum the backend acts on; shorter queries come back empty.
private let minimumQueryLength = 2
private let debounceInterval = Duration.milliseconds(300)

@Observable
@MainActor
final class SearchModel {

    private(set) var state: ViewState<[SearchHit]> = .empty
    private(set) var added: Set<ProviderTitle> = []
    /// Titles with an add in flight, so a second tap cannot send a second
    /// request before the first has answered.
    private(set) var adding: Set<ProviderTitle> = []
    /// Quick statuses set from this screen (#159), by title, so a row
    /// says "Watched" at once rather than after the next search.
    private(set) var statuses: [ProviderTitle: QuickStatus] = [:]
    /// An add or quick status the server refused (#367). The list stays on
    /// screen and the row goes back, so this is what tells the user to try
    /// again; Android shows the same line in a snackbar.
    var actionFailure: APIFailure?

    /// What people are watching this week, shown while the box is empty.
    ///
    /// Held apart from `state` rather than loaded into it: returning to an
    /// empty box should not cost a request, and a search that found nothing
    /// must still read as "nothing found" rather than silently becoming a
    /// chart.
    private(set) var trending: ViewState<[SearchHit]> = .loading

    /// Whether the box holds enough to have searched for anything.
    var isSearching: Bool {
        query.trimmingCharacters(in: .whitespacesAndNewlines).count >= minimumQueryLength
    }

    /// The list on screen, chosen by the box rather than by whichever load
    /// finished last, narrowed to the scope while searching (#227).
    var visible: ViewState<[SearchHit]> {
        // With nothing typed, the Anime scope (#263) shows popular anime
        // rather than the week's chart narrowed to the few anime in it.
        isSearching ? Self.narrow(state, to: scope)
            : scope == .anime ? anime : Self.narrow(trending, to: scope)
    }

    /// A list narrowed to one scope. Trending too, so a scope tapped before
    /// typing visibly does something (a Films or Series shelf).
    nonisolated static func narrow(_ list: ViewState<[SearchHit]>, to scope: SearchScope) -> ViewState<[SearchHit]> {
        guard scope != .all else { return list }
        switch list {
        case .content(let hits):
            let kept = hits.filter(scope.includes)
            return kept.isEmpty ? .empty : .content(kept)
        case .refreshing(let hits):
            // Still loading: no "No results" flash while typing.
            let kept = hits.filter(scope.includes)
            return kept.isEmpty ? .loading : .refreshing(kept)
        default:
            return list
        }
    }

    /// All, Films or Series, under the search box as in Music and TV.
    /// Narrows what is shown, not what is asked: one request covers all three.
    var scope = SearchScope.all {
        didSet {
            if scope == .anime, !animeLoaded { Task { await loadAnime() } }
            // Into or out of Anime, a typed query is asked again: the server
            // finds anime past the first page of a mixed search.
            if isSearching, (scope == .anime) != (oldValue == .anime) { scheduleSearch() }
        }
    }

    /// Popular anime series, loaded the first time the Anime scope is chosen.
    private(set) var anime: ViewState<[SearchHit]> = .loading
    @ObservationIgnored private var animeLoaded = false

    func loadAnime() async {
        animeLoaded = true
        anime = .loading
        do {
            let page = try await client.popularAnime()
            anime = page.results.isEmpty ? .empty : .content(page.results)
        } catch {
            animeLoaded = false
            anime = .failed(error)
        }
    }

    var query: String = "" {
        didSet { scheduleSearch() }
    }

    private let client: WatchGuruClient
    private let offline: OfflineClient
    private var searchTask: Task<Void, Never>?

    init(client: WatchGuruClient, offline: OfflineClient) {
        self.client = client
        self.offline = offline
    }

    /// Debounces, then searches.
    ///
    /// Cancelling the previous task is what stops a slow response for "brea"
    /// landing after "break" and overwriting newer results — the classic
    /// search-as-you-type bug.
    private func scheduleSearch() {
        searchTask?.cancel()
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)

        guard text.count >= minimumQueryLength else {
            // Not an error: an empty box is the screen's resting state, and one
            // character is on the way to a real query.
            state = .empty
            return
        }

        searchTask = Task {
            try? await Task.sleep(for: debounceInterval)
            guard !Task.isCancelled else { return }
            await search(text)
        }
    }

    func retry() {
        if isSearching {
            scheduleSearch()
        } else if scope == .anime {
            Task { await loadAnime() }
        } else {
            Task { await loadTrending() }
        }
    }

    /// Loads the shelf once, when the screen first appears.
    func loadTrending() async {
        trending = .loading
        do {
            let page = try await client.trending()
            trending = page.results.isEmpty ? .empty : .content(page.results)
        } catch {
            // Shown as an error rather than as an empty shelf: the screen has
            // nothing else on it, and "nothing is trending this week" is a
            // claim about the world rather than about the network.
            trending = .failed(error)
        }
    }

    /// Results opened since the last search, so coming back to one and
    /// opening it again is not a second `search_result_opened`.
    @ObservationIgnored private var openedResults: Set<ProviderTitle> = []

    /// Counts a search result opened, with its place in the list as shown.
    /// Not a trending title: that is not a search.
    func opened(_ title: ProviderTitle) {
        guard isSearching, let hits = visible.value,
              let index = hits.firstIndex(where: { $0.providerTitle == title }),
              openedResults.insert(title).inserted else { return }
        UsageAnalytics.log(.searchResultOpened(
            UsageAnalytics.MediaType(raw: title.titleType.rawValue), position: index + 1))
    }

    private func search(_ text: String) async {
        openedResults = []
        if let current = state.value {
            state = .refreshing(current)
        } else {
            state = .loading
        }

        do {
            let page = try await client.search(text, anime: scope == .anime)
            guard !Task.isCancelled else { return }
            state = page.results.isEmpty ? .empty : .content(page.results)
            UsageAnalytics.log(.search(results: page.results.count))
        } catch {
            guard !Task.isCancelled else { return }
            state = .failed(error)
        }
    }

    /// Adds a hit to the library straight from the results list.
    ///
    /// The backend imports the title from the provider as part of this call,
    /// so there is nothing to do first.
    func addToLibrary(_ hit: SearchHit) async {
        guard hit.library == nil, !adding.contains(hit.providerTitle), !added.contains(hit.providerTitle) else { return }
        adding.insert(hit.providerTitle)
        defer { adding.remove(hit.providerTitle) }

        let request = AddToWatchlist(
            providerId: hit.providerId,
            titleType: AddToWatchlist.TitleType(rawValue: hit.titleType.rawValue) ?? .movie
        )
        // Queued counts as added: it is stored and it will be sent. Only a
        // refusal from the server leaves the row untouched.
        if case .failed(let failure) = await offline.addToLibrary(request, source: .search) {
            actionFailure = failure
            return
        }
        added.insert(hit.providerTitle)
    }

    /// The quick status a hit is known to have: one set here since the
    /// screen opened, else the server's. Nil for anything else, including
    /// titles not in the library.
    func quickStatus(of hit: SearchHit) -> QuickStatus? {
        statuses[hit.providerTitle] ?? QuickStatus(raw: hit.library?.status.rawValue)
    }

    /// Any status a hit is known to have, including those with no quick one.
    func knownStatus(of hit: SearchHit) -> String? {
        statuses[hit.providerTitle]?.rawValue ?? hit.library?.status.rawValue
    }

    /// Whether a hit is in the library, as far as this screen knows.
    func isInLibrary(_ hit: SearchHit) -> Bool {
        hit.library != nil || added.contains(hit.providerTitle) || statuses[hit.providerTitle] != nil
    }

    /// Gives one or many results a quick status, adding those not yet in
    /// the library (#159).
    ///
    /// The rows change at once; the writes go one by one through the queue.
    /// A result in the library is updated by its item id; one that is not,
    /// or was added from here a moment ago, is added with the status, and
    /// the client sets the status if the add found it already there.
    ///
    /// A result with a write already in flight (an add, or a quick status a
    /// moment ago) is skipped, so two quick taps cannot race and leave the
    /// server on the older status while the row shows the newer.
    ///
    /// - Returns: whether anything changed and nothing was refused, for the
    ///   haptic.
    @discardableResult
    func setStatus(_ status: QuickStatus, hits: [SearchHit]) async -> Bool {
        let changing = hits.filter { quickStatus(of: $0) != status && !adding.contains($0.providerTitle) }
        guard !changing.isEmpty else { return false }
        var previous: [ProviderTitle: QuickStatus?] = [:]
        for hit in changing {
            previous[hit.providerTitle] = statuses[hit.providerTitle]
            statuses[hit.providerTitle] = status
            adding.insert(hit.providerTitle)
        }
        var refused = false

        for hit in changing {
            defer { adding.remove(hit.providerTitle) }
            let written: OfflineClient.Written
            if let itemId = hit.library?.itemId {
                written = await offline.updateLibraryItem(
                    itemId: itemId, UpdateWatchlistItem(status: status.updateStatus),
                    mediaType: UsageAnalytics.MediaType(raw: hit.titleType.rawValue), source: .search)
            } else {
                written = await offline.addToLibrary(AddToWatchlist(
                    providerId: hit.providerId,
                    status: status.addStatus,
                    titleType: AddToWatchlist.TitleType(rawValue: hit.titleType.rawValue) ?? .movie
                ), forceStatus: true, source: .search)
            }
            if case .failed(let failure) = written {
                // Back to what the row showed before, for this one only.
                statuses[hit.providerTitle] = previous[hit.providerTitle] ?? nil
                // One message for the lot, not one per title.
                if !refused { actionFailure = failure }
                refused = true
            } else {
                added.insert(hit.providerTitle)
            }
        }
        return !refused
    }
}

/// The scopes under the search box (#227).
enum SearchScope: String, CaseIterable, Identifiable {
    case all, films, series, anime

    var id: Self { self }

    /// Whether a hit belongs in this scope; Anime (#263) is the server's flag.
    func includes(_ hit: SearchHit) -> Bool {
        switch self {
        case .all: true
        case .films: hit.titleType == .movie
        case .series: hit.titleType == .tvSeries
        case .anime: hit.anime == true
        }
    }

    var label: LocalizedStringKey {
        switch self {
        case .all: "All"
        case .films: "Films"
        case .series: "Series"
        case .anime: "Anime"
        }
    }
}

/// The last few searches on this device, offered when the box is empty
/// (#227), as Music, TV and the App Store do. Kept on the device only and
/// cleared on sign-out (Session), since what someone searched for is theirs.
enum RecentSearches {

    static let key = "search.recent"
    static let limit = 8

    static func load(_ stored: String) -> [String] {
        (try? JSONDecoder().decode([String].self, from: Data(stored.utf8))) ?? []
    }

    /// The list with `query` first, without duplicates (ignoring case), capped.
    static func adding(_ query: String, to list: [String]) -> [String] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 2 else { return list }
        let rest = list.filter { $0.caseInsensitiveCompare(trimmed) != .orderedSame }
        return Array(([trimmed] + rest).prefix(limit))
    }

    static func encode(_ list: [String]) -> String {
        (try? String(data: JSONEncoder().encode(list), encoding: .utf8)) ?? ""
    }
}
