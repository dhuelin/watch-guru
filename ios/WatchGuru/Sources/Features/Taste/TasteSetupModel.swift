import Foundation
import WatchGuruAPI

/// The swipe-based taste setup (#120): the deck, what was swiped, and undo.
///
/// The server builds the deck, so each batch already reflects every swipe it
/// has seen. Swipes are sent one after another in the order they were made, so
/// an undo can never overtake the swipe it takes back.
@Observable
@MainActor
final class TasteSetupModel {

    enum Verdict: Sendable {
        case seen, want, notInterested, skip

        var api: TasteSwipe.Verdict {
            switch self {
            case .seen: .seen
            case .want: .want
            case .notInterested: .notInterested
            case .skip: .skip
            }
        }
    }

    struct Swiped: Identifiable {
        let card: TasteCard
        let verdict: Verdict
        /// A series marked as watched that is in progress, so that Up Next keeps it.
        var stillWatching = false

        var id: String { TasteSetupModel.key(card) }
        /// A series somebody has seen: the summary asks whether they still watch it.
        var isWatchedSeries: Bool { verdict == .seen && card.titleType != .movie }
    }

    /// The cards still to sort, top card first.
    private(set) var cards: [TasteCard] = []
    private(set) var isLoading = false
    private(set) var failure: APIFailure?
    /// The last swipes, newest last, for undo.
    private(set) var history: [Swiped] = []
    /// What the server has learned so far.
    private(set) var profile: TasteProfileResponse?
    /// A short line about the last swipe, for VoiceOver and the caption under the buttons.
    private(set) var lastAction: Verdict?
    /// The last swipe was a series marked as seen: the caption offers "still watching".
    private(set) var canMarkStillWatching = false
    /// Some answers did not reach the server even after retrying.
    private(set) var unsaved = 0

    var kinds: TastePreferences.Kinds = .both
    var genres: Set<TastePreferences.Genres> = []

    /// Swipes made in this sitting.
    var swipedCount: Int { history.count }
    /// A suggestion, not a limit: after this many the taste is usable.
    let suggested = 30

    /// Told when "still watching" changed the library, so that Up Next is
    /// read behind the setup and is there when it closes (#416).
    @ObservationIgnored var onLibraryChanged: (@MainActor () -> Void)?

    private var seenKeys: Set<String> = []
    private var queue: Task<Void, Never>?
    /// Bumped when the quick picks change: a batch asked for before that is
    /// in the old genres and is dropped when it arrives.
    private var generation = 0
    private var loadingGeneration: Int?
    private let client: WatchGuruClient

    init(client: WatchGuruClient) {
        self.client = client
    }

    /// The quick picks as last saved, so reopening the setup keeps them.
    func start() async {
        if let loaded = try? await client.tasteProfile() {
            profile = loaded
            let saved = TastePreferences.Kinds(rawValue: loaded.kinds.rawValue) ?? .both
            kinds = saved == .unknownDefaultOpenApi ? .both : saved
            genres = Set(loaded.genres.compactMap { TastePreferences.Genres(rawValue: $0.rawValue) })
        }
        await loadMoreIfNeeded()
    }

    func savePicks() async {
        let preferences = TastePreferences(genres: Array(genres).sorted { $0.rawValue < $1.rawValue }, kinds: kinds)
        generation += 1
        // The deck loaded before the picks is in the wrong genres now.
        cards = []
        enqueue { [client, weak self] in
            let saved = await Self.retrying { try await client.updateTastePreferences(preferences) }
            if !saved { await self?.noteUnsaved() }
        }
        await loadMoreIfNeeded()
    }

    /// Keeps a few cards ahead, so the deck never stalls on the network.
    func loadMoreIfNeeded() async {
        guard cards.count <= 4, loadingGeneration != generation else { return }
        let mine = generation
        loadingGeneration = mine
        isLoading = true
        defer {
            if loadingGeneration == mine {
                loadingGeneration = nil
                isLoading = false
            }
        }
        do {
            // Waits for swipes (and picks) still on their way, or the server
            // would send some of those titles again, or the old genres.
            await queue?.value
            let batch = try await client.tasteDeck(count: 10)
            guard mine == generation else { return }
            failure = nil
            let shown = Set(cards.map(Self.key))
            let fresh = batch.filter { !shown.contains(Self.key($0)) && !seenKeys.contains(Self.key($0)) }
            cards.append(contentsOf: fresh)
        } catch {
            guard mine == generation else { return }
            failure = error
        }
    }

    /// Sorts the top card, but only if it is still the one the person decided
    /// on: an animation or a details sheet can outlive the card it was for.
    @discardableResult
    func swipe(_ verdict: Verdict, cardKey: String) -> Bool {
        guard let card = cards.first, Self.key(card) == cardKey else { return false }
        cards.removeFirst()
        history.append(Swiped(card: card, verdict: verdict))
        seenKeys.insert(Self.key(card))
        lastAction = verdict
        canMarkStillWatching = verdict == .seen && card.titleType != .movie
        send(card, verdict: verdict, stillWatching: nil)
        let learnNow = swipedCount % 5 == 0
        Task {
            if learnNow { await refreshProfile() }
            await loadMoreIfNeeded()
        }
        return true
    }

    /// The series just swiped as seen is one the person is still watching:
    /// in progress rather than finished, so Up Next keeps it.
    func markStillWatching() {
        guard canMarkStillWatching, let last = history.last, last.verdict == .seen else { return }
        setStillWatching(last.id, true)
    }

    /// The same from the summary, for any series of this sitting, and back
    /// (#416): the offer under the card goes with the next swipe.
    func setStillWatching(_ id: Swiped.ID, _ on: Bool) {
        guard let index = history.firstIndex(where: { $0.id == id && $0.isWatchedSeries }),
              history[index].stillWatching != on else { return }
        history[index].stillWatching = on
        if index == history.indices.last { canMarkStillWatching = !on }
        send(history[index].card, verdict: .seen, stillWatching: on)
        enqueue { [weak self] in await self?.onLibraryChanged?() }
    }

    private func send(_ card: TasteCard, verdict: Verdict, stillWatching: Bool?) {
        let request = TasteSwipe(
            genreIds: card.genreIds,
            providerId: card.providerId,
            stillWatching: stillWatching,
            title: card.title,
            titleType: card.titleType == .movie ? .movie : .tvSeries,
            verdict: verdict.api)
        enqueue { [client, weak self] in
            let saved = await Self.retrying { _ = try await client.recordTasteSwipe(request) }
            if !saved { await self?.noteUnsaved() }
        }
    }

    private func noteUnsaved() {
        unsaved += 1
    }

    /// Three tries over about seven seconds: long enough for a tunnel or a
    /// lift, short enough that the queue behind it does not stall for long.
    private nonisolated static func retrying(_ call: @Sendable () async throws -> Void) async -> Bool {
        for attempt in 0..<3 {
            do {
                try await call()
                return true
            } catch {
                if attempt < 2 { try? await Task.sleep(for: .seconds(attempt == 0 ? 2 : 5)) }
            }
        }
        return false
    }

    func undo() {
        guard let last = history.popLast() else { return }
        cards.insert(last.card, at: 0)
        seenKeys.remove(Self.key(last.card))
        lastAction = nil
        canMarkStillWatching = false
        let card = last.card
        enqueue { [client, weak self] in
            let saved = await Self.retrying {
                try await client.undoTasteSwipe(
                    providerId: card.providerId, titleType: card.titleType == .movie ? .movie : .tvSeries)
            }
            if !saved { await self?.noteUnsaved() }
        }
    }

    func refreshProfile() async {
        await queue?.value
        if let loaded = try? await client.tasteProfile() {
            profile = loaded
        }
    }

    /// Waits until every swipe so far has reached the server (or given up).
    func drain() async {
        await queue?.value
    }

    /// Done or skipped: waits for the last swipes, then says so to the server.
    /// Retried, or the first-run setup would come back on the next launch.
    func finish() async {
        await queue?.value
        _ = await Self.retrying { [client] in try await client.finishTasteSetup() }
        await refreshProfile()
    }

    private func enqueue(_ work: @escaping @Sendable () async -> Void) {
        let previous = queue
        queue = Task {
            await previous?.value
            await work()
        }
    }

    nonisolated static func key(_ card: TasteCard) -> String {
        "\(card.titleType.rawValue):\(card.providerId)"
    }
}

/// The apps' names for the server's taste genres.
enum TasteGenreName {

    /// In the order the quick picks show them: the most common first.
    static let all: [String] = [
        TasteGenreShare.Genre.crime, .scifi, .comedy, .drama, .thriller, .fantasy, .animation, .documentary,
        .romance, .horror, .action, .reality, .mystery, .family, .history,
    ].map(\.rawValue)

    static func label(_ key: String) -> String {
        guard let genre = TasteGenreShare.Genre(rawValue: key) else { return key.capitalized }
        return switch genre {
        case .action: String(localized: "Action")
        case .animation: String(localized: "Animation")
        case .comedy: String(localized: "Comedy")
        case .crime: String(localized: "Crime")
        case .documentary: String(localized: "Documentary")
        case .drama: String(localized: "Drama")
        case .family: String(localized: "Family")
        case .fantasy: String(localized: "Fantasy")
        case .history: String(localized: "History & war")
        case .horror: String(localized: "Horror")
        case .mystery: String(localized: "Mystery")
        case .reality: String(localized: "Reality & talk")
        case .romance: String(localized: "Romance")
        case .scifi: String(localized: "Sci-fi")
        case .thriller: String(localized: "Thriller")
        // Left out where the answer arrives, WatchGuruClient.tasteProfile.
        case .unknownDefaultOpenApi: ""
        }
    }
}
