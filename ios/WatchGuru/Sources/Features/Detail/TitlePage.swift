import Foundation
import WatchGuruAPI

/// A change made on the title screen, as far as that screen can show it.
///
/// The screen shows a change with the tap that makes it (#414) and keeps
/// showing it while it waits for a connection (#413). What the server makes
/// of it is read afterwards and replaces this.
enum TitleChange: Equatable, Sendable {
    case episode(id: Int64, watched: Bool)
    /// Every aired episode of the main run up to and including this one.
    case upTo(episodeId: Int64)
    case season(Int)
    case status(LibraryEntry.Status)
    /// Nil takes the rating back.
    case rating(Int?)
    case added
    case removed

    /// One value picked out of several, where the last one picked holds.
    enum Choice { case status, rating }

    var choice: Choice? {
        switch self {
        case .status: .status
        case .rating: .rating
        default: nil
        }
    }

    /// Whether episodes are ticked with it.
    var ticks: Bool {
        switch self {
        case .episode(_, let watched): watched
        case .upTo, .season: true
        case .status, .rating, .added, .removed: false
        }
    }

    /// Whether it is about the library entry, rather than the episodes.
    var changesEntry: Bool {
        switch self {
        case .status, .rating, .added, .removed: true
        case .episode, .upTo, .season: false
        }
    }
}

/// What the title screen knows about one title.
struct TitlePage: Equatable, Sendable {

    var title: TitleResponse
    /// Nil for a film, and when it could not be read.
    var progress: TitleProgress?
    /// Nil for a film, and when they could not be read.
    var seasons: SeasonsResponse?
    /// Put into the library by a change the server has not answered yet. Not
    /// an entry: the server assigns the id that a status or a rating is
    /// written to, so until then there is nothing here to change.
    var added = false

    init(title: TitleResponse, progress: TitleProgress? = nil, seasons: SeasonsResponse? = nil) {
        self.title = title
        self.progress = progress
        self.seasons = seasons
    }

    /// The page as it is once the changes have been made, in this order.
    func with(_ changes: [TitleChange]) -> TitlePage {
        var page = self
        for change in changes { page.make(change) }
        return page
    }

    mutating func make(_ change: TitleChange) {
        switch change {
        case .episode(let id, let watched):
            if watched { mark { $0.id == id } } else { unmark(id) }

        case .upTo(let id):
            // The server leaves specials alone in both directions.
            guard let last = episodes.first(where: { $0.id == id }), last.seasonNumber > 0 else { return }
            mark { $0.seasonNumber > 0 && !Self.comes($0, after: last) }

        case .season(let number):
            mark { $0.seasonNumber == number }

        case .status(let status):
            guard title.library != nil else { return }
            title.library?.status = status
            // Watched, for a series, ticks its episodes too (#168).
            if status == .completed { mark { $0.seasonNumber > 0 } }

        case .rating(let rating):
            title.library?.rating = rating.map { Double($0) }

        case .added:
            if title.library == nil { added = true }

        case .removed:
            title.library = nil
            added = false
        }
    }

    /// The changes among those waiting that are about this title, in the
    /// order they were made. The queue holds those of every title.
    func changes(in waiting: [PendingMutation]) -> [TitleChange] {
        waiting.flatMap { changes(of: $0) }
    }

    private func changes(of mutation: PendingMutation) -> [TitleChange] {
        switch mutation {
        case .markEpisodeWatched(_, let episodeId, let titleId, _, _):
            return titleId == title.id ? [.episode(id: episodeId, watched: true)] : []
        case .unmarkEpisode(_, let episodeId, _):
            // Names no title: about this one if the episode is in its list.
            return holds(episodeId) ? [.episode(id: episodeId, watched: false)] : []
        case .markWatchedUpTo(_, let episodeId, let titleId, _):
            return titleId.map { $0 == title.id } ?? holds(episodeId) ? [.upTo(episodeId: episodeId)] : []
        case .markSeasonWatched(_, let titleId, let seasonNumber, _):
            return titleId == title.id ? [.season(seasonNumber)] : []
        case .addToLibrary(_, let providerId, let titleType, _, _):
            return providerId == title.providerId && titleType == title.titleType.rawValue ? [.added] : []
        case .updateLibraryItem(_, let itemId, let status, let rating, let clearRating):
            guard itemId == title.library?.itemId else { return [] }
            var changes: [TitleChange] = []
            if let status = status.flatMap(LibraryEntry.Status.init(rawValue:)) { changes.append(.status(status)) }
            if clearRating == true {
                changes.append(.rating(nil))
            } else if let rating {
                changes.append(.rating(Int(rating.rounded())))
            }
            return changes
        case .removeFromLibrary(_, let itemId):
            return itemId == title.library?.itemId ? [.removed] : []
        case .logFilmWatched, .reviewEpisode:
            return []
        }
    }

    // MARK: - Episodes

    private func holds(_ id: Int64) -> Bool { episodes.contains { $0.id == id } }

    private var episodes: [EpisodeResponse] { (seasons?.seasons ?? []).flatMap(\.episodes) }

    /// The aired episodes of the series proper, in order.
    private var mainRun: [EpisodeResponse] {
        episodes.filter { $0.aired && $0.seasonNumber > 0 }.sorted { Self.comes($1, after: $0) }
    }

    private static func comes(_ episode: EpisodeResponse, after other: EpisodeResponse) -> Bool {
        (episode.seasonNumber, episode.episodeNumber) > (other.seasonNumber, other.episodeNumber)
    }

    /// Ticks the aired episodes that match and are not ticked yet.
    private mutating func mark(_ matches: (EpisodeResponse) -> Bool) {
        let marked = episodes.filter { $0.aired && !$0.watched && matches($0) }
        guard !marked.isEmpty else { return }
        change(Set(marked.map(\.id))) { episode in
            episode.watched = true
            episode.watchCount = max(episode.watchCount, 1)
        }
        let latest = marked.filter { $0.seasonNumber > 0 }.max { Self.comes($1, after: $0) }
        if let latest { setNext(next(after: latest)) }
    }

    private mutating func unmark(_ id: Int64) {
        guard let episode = episodes.first(where: { $0.id == id && $0.watched }) else { return }
        change([id]) { episode in
            episode.watched = false
            episode.watchCount = 0
        }
        guard episode.seasonNumber > 0 else { return }
        let shown = progress?.nextEpisodeId.flatMap { id in episodes.first { $0.id == id } }
        // The episode after the one watched last comes next. Which one was
        // watched last, only the server knows. Unticking the last one ticked
        // is what people do, and then it is most likely the last one still
        // ticked before it: E8 ticked by mistake after E1 to E3 and taken
        // back leaves E4 next, not E8.
        if let shown, !Self.comes(shown, after: episode) { return }
        let laterOneWatched = mainRun.contains { other in
            other.watched && Self.comes(other, after: episode)
                && (shown.map { Self.comes($0, after: other) } ?? true)
        }
        guard !laterOneWatched else { return }
        let run = mainRun
        let latest = run.last { $0.watched && !Self.comes($0, after: episode) }
        setNext(run.first { other in
            !other.watched && (latest.map { Self.comes(other, after: $0) } ?? true)
        })
    }

    /// Applies `edit` to the episodes named and moves the counts with them.
    private mutating func change(_ ids: Set<Int64>, _ edit: (inout EpisodeResponse) -> Void) {
        guard var shown = seasons else { return }
        var movedInMainRun = 0
        for index in shown.seasons.indices {
            var season = shown.seasons[index]
            guard season.episodes.contains(where: { ids.contains($0.id) }) else { continue }
            let before = season.episodes.filter(\.watched).count
            for place in season.episodes.indices where ids.contains(season.episodes[place].id) {
                edit(&season.episodes[place])
            }
            // By the difference rather than counted anew, so a count the
            // server made by its own rule is not replaced by this one's.
            let moved = season.episodes.filter(\.watched).count - before
            season.watchedEpisodes = min(max(season.watchedEpisodes + moved, 0), season.airedEpisodes)
            if season.seasonNumber > 0 { movedInMainRun += moved }
            shown.seasons[index] = season
        }
        seasons = shown
        if var counts = progress {
            counts.watchedEpisodes = min(max(counts.watchedEpisodes + movedInMainRun, 0), counts.airedEpisodes)
            counts.percentComplete = counts.airedEpisodes == 0
                ? 0
                : Int((Double(counts.watchedEpisodes) * 100 / Double(counts.airedEpisodes)).rounded())
            progress = counts
        }
    }

    /// What to watch after `latest` has been watched: the server's rule. The
    /// first one left after it; none when it was the last to air; the first
    /// gap anywhere when only watched ones follow.
    private func next(after latest: EpisodeResponse) -> EpisodeResponse? {
        let run = mainRun
        let following = run.filter { Self.comes($0, after: latest) }
        if let left = following.first(where: { !$0.watched }) { return left }
        return following.isEmpty ? nil : run.first { !$0.watched }
    }

    private mutating func setNext(_ next: EpisodeResponse?) {
        progress?.nextEpisodeId = next?.id
        progress?.nextEpisodeCode = next?.code
        progress?.nextEpisodeName = next?.name
    }
}
