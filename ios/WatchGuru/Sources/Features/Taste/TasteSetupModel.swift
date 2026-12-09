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

    /// The cards still to sort, top card first.
    private(set) var cards: [TasteCard] = []
    private(set) var isLoading = false
    private(set) var failure: APIFailure?
    /// The last swipes, newest last, for undo.
    private(set) var history: [(card: TasteCard, verdict: Verdict)] = []
    /// What the server has learned so far.
    private(set) var profile: TasteProfileResponse?
    /// A short line about the last swipe, for VoiceOver and the caption under the buttons.
    private(set) var lastAction: Verdict?

    var kinds: TastePreferences.Kinds = .both
    var genres: Set<TastePreferences.Genres> = []

    /// Swipes made in this sitting.
    var swipedCount: Int { history.count }
    /// A suggestion, not a limit: after this many the taste is usable.
    let suggested = 30

    private var seenKeys: Set<String> = []
    private var queue: Task<Void, Never>?
    private let client: WatchGuruClient

    init(client: WatchGuruClient) {
        self.client = client
    }

    /// The quick picks as last saved, so reopening the setup keeps them.
    func start() async {
        if let loaded = try? await client.tasteProfile() {
            profile = loaded
            kinds = TastePreferences.Kinds(rawValue: loaded.kinds.rawValue) ?? .both
            genres = Set(loaded.genres.compactMap { TastePreferences.Genres(rawValue: $0.rawValue) })
        }
        await loadMoreIfNeeded()
    }

    func savePicks() async {
        let preferences = TastePreferences(genres: Array(genres).sorted { $0.rawValue < $1.rawValue }, kinds: kinds)
        try? await client.updateTastePreferences(preferences)
        // The deck loaded before the picks is in the wrong genres now.
        cards = []
        await loadMoreIfNeeded()
    }

    /// Keeps a few cards ahead, so the deck never stalls on the network.
    func loadMoreIfNeeded() async {
        guard cards.count <= 4, !isLoading else { return }
        isLoading = true
        defer { isLoading = false }
        do {
            // Waits for swipes still on their way, or the server would send
            // some of those titles again.
            await queue?.value
            let batch = try await client.tasteDeck(count: 10)
            failure = nil
            let shown = Set(cards.map(Self.key))
            let fresh = batch.filter { !shown.contains(Self.key($0)) && !seenKeys.contains(Self.key($0)) }
            cards.append(contentsOf: fresh)
        } catch {
            failure = error
        }
    }

    func swipe(_ verdict: Verdict) {
        guard let card = cards.first else { return }
        cards.removeFirst()
        history.append((card, verdict))
        seenKeys.insert(Self.key(card))
        lastAction = verdict
        let request = TasteSwipe(
            genreIds: card.genreIds,
            providerId: card.providerId,
            title: card.title,
            titleType: card.titleType == .movie ? .movie : .tvSeries,
            verdict: verdict.api)
        let learnNow = swipedCount % 5 == 0
        enqueue { [client] in
            _ = try? await client.recordTasteSwipe(request)
        }
        Task {
            if learnNow { await refreshProfile() }
            await loadMoreIfNeeded()
        }
    }

    func undo() {
        guard let last = history.popLast() else { return }
        cards.insert(last.card, at: 0)
        seenKeys.remove(Self.key(last.card))
        lastAction = nil
        let card = last.card
        enqueue { [client] in
            try? await client.undoTasteSwipe(
                providerId: card.providerId, titleType: card.titleType == .movie ? .movie : .tvSeries)
        }
    }

    func refreshProfile() async {
        await queue?.value
        if let loaded = try? await client.tasteProfile() {
            profile = loaded
        }
    }

    /// Done or skipped: waits for the last swipes, then says so to the server.
    func finish() async {
        await queue?.value
        try? await client.finishTasteSetup()
        await refreshProfile()
    }

    private func enqueue(_ work: @escaping @Sendable () async -> Void) {
        let previous = queue
        queue = Task {
            await previous?.value
            await work()
        }
    }

    private static func key(_ card: TasteCard) -> String {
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
        }
    }
}
