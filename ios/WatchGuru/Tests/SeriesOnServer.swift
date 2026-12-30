import Foundation
import WatchGuruAPI
@testable import WatchGuru

/// One title as a server keeps it, for tests of the title screen (#413, #414).
///
/// Severance: a special, a season of three, and a season of two with a third
/// episode that has not aired. Marks change it, reads answer from it.
final class SeriesOnServer: @unchecked Sendable {

    static let titleId: Int64 = 9
    static let providerId: Int64 = 42
    static let itemId: Int64 = 7
    private static let unaired: Int64 = 203
    private static let shape: [(season: Int, episodes: [Int64])] = [
        (0, [1]), (1, [101, 102, 103]), (2, [201, 202, 203]),
    ]

    private let lock = NSLock()
    private let type: TitleResponse.TitleType
    private var watchedEpisodes: Set<Int64>
    private var entry: LibraryEntry.Status?

    init(watched: Set<Int64> = [101], status: LibraryEntry.Status? = .watching, type: TitleResponse.TitleType = .tvSeries) {
        watchedEpisodes = watched
        entry = status
        self.type = type
    }

    var watched: Set<Int64> { lock.withLock { watchedEpisodes } }
    var status: LibraryEntry.Status? { lock.withLock { entry } }

    /// What the viewings make of the library entry. A mark by hand takes a
    /// series on, wherever it was; unticking leaves one that is on hold or
    /// dropped where it is. Under the lock.
    private func moveStatus(byMark: Bool) {
        guard type == .tvSeries else { return }
        // The first mark by hand adds a series that is not there (#407).
        if !byMark, entry == nil || entry == .onHold || entry == .dropped { return }
        if watchedEpisodes.isEmpty {
            entry = .watchlist
        } else {
            entry = watchedEpisodes.isSuperset(of: Self.aired(in: 1, 2)) ? .completed : .watching
        }
    }

    enum Path {
        static let title = "GET /api/v1/titles/\(titleId)"
        static let seasons = "GET /api/v1/titles/\(titleId)/seasons"
        static let progress = "GET /api/v1/me/watchlist/titles/\(titleId)/progress"
        static let add = "POST /api/v1/me/watchlist"
        static let update = "PATCH /api/v1/me/watchlist/\(itemId)"
        static let remove = "DELETE /api/v1/me/watchlist/\(itemId)"
    }

    private static func aired(in seasons: Int...) -> [Int64] {
        shape.filter { seasons.contains($0.season) }.flatMap(\.episodes).filter { $0 != unaired }
    }

    /// The episode a mark is about.
    static func marked(_ request: StubServer.Request) -> Int64? {
        guard request.line == StubServer.Path.mark else { return nil }
        return episode(in: request)
    }

    private static func episode(in request: StubServer.Request) -> Int64? {
        let fields = try? JSONSerialization.jsonObject(with: request.body) as? [String: Any]
        return (fields?["episodeId"] as? NSNumber)?.int64Value
    }

    func answer(_ request: StubServer.Request) -> StubServer.Answer {
        lock.withLock {
            switch request.line {
            case Path.title:
                return .json(Self.title(entry, type: type))
            case Path.seasons:
                return .json(Self.seasons(watched: watchedEpisodes))
            case Path.progress:
                return .json(Self.progress(watched: watchedEpisodes))
            case Path.add:
                entry = .watchlist
                return .json(item(.watchlist))
            case Path.remove:
                entry = nil
                return .done
            case StubServer.Path.season:
                let fields = try? JSONSerialization.jsonObject(with: request.body) as? [String: Any]
                if let season = (fields?["seasonNumber"] as? NSNumber)?.intValue {
                    watchedEpisodes.formUnion(Self.aired(in: season))
                    moveStatus(byMark: true)
                }
                return StubServer.usual(request)
            case StubServer.Path.upTo:
                if let last = Self.episode(in: request) {
                    watchedEpisodes.formUnion(Self.aired(in: 1, 2).filter { $0 <= last })
                    moveStatus(byMark: true)
                }
                return StubServer.usual(request)
            case StubServer.Path.mark:
                if let id = Self.marked(request) {
                    watchedEpisodes.insert(id)
                    moveStatus(byMark: true)
                }
                return StubServer.usual(request)
            default:
                if request.method == "DELETE", let id = Int64(request.path.split(separator: "/").last ?? "") {
                    watchedEpisodes.remove(id)
                    moveStatus(byMark: false)
                    return .done
                }
                if request.path == "/api/v1/me/watchlist/\(Self.itemId)" {
                    let fields = try? JSONSerialization.jsonObject(with: request.body) as? [String: Any]
                    if let status = (fields?["status"] as? String).flatMap(LibraryEntry.Status.init(rawValue:)) {
                        entry = status
                        // Watched ticks the series proper (#168).
                        if status == .completed, type == .tvSeries { watchedEpisodes.formUnion(Self.aired(in: 1, 2)) }
                    }
                    return .json(item(.watching))
                }
                return .status(404)
            }
        }
    }

    private func item(_ status: WatchlistItemResponse.Status) -> WatchlistItemResponse {
        WatchlistItemResponse(
            addedAt: Date(timeIntervalSince1970: 1_800_000_000), favorite: false, id: Self.itemId,
            priority: 0, status: status, title: Self.title(nil, type: type))
    }

    // MARK: - The answers, also for tests without a server

    static func title(_ status: LibraryEntry.Status?, type: TitleResponse.TitleType = .tvSeries) -> TitleResponse {
        TitleResponse(
            availability: [], genres: [], id: titleId,
            library: status.map { LibraryEntry(itemId: itemId, status: $0) },
            primaryTitle: "Severance", providerId: providerId, titleType: type)
    }

    static func seasons(watched: Set<Int64>) -> SeasonsResponse {
        SeasonsResponse(
            primaryTitle: "Severance",
            seasons: shape.map { number, ids in
                SeasonResponse(
                    airedEpisodes: ids.filter { $0 != unaired }.count,
                    episodes: ids.enumerated().map { index, id in
                        EpisodeResponse(
                            aired: id != unaired,
                            code: "S0\(number)E0\(index + 1)",
                            episodeNumber: index + 1,
                            id: id,
                            name: "Episode \(id)",
                            seasonNumber: number,
                            watchCount: watched.contains(id) ? 1 : 0,
                            watched: watched.contains(id))
                    },
                    id: Int64(number),
                    seasonNumber: number,
                    watchedEpisodes: ids.filter { watched.contains($0) }.count)
            },
            titleId: titleId)
    }

    /// As the server counts it, for somebody who watched in order.
    static func progress(watched: Set<Int64>) -> TitleProgress {
        let run = seasons(watched: watched).seasons
            .filter { $0.seasonNumber > 0 }.flatMap(\.episodes).filter(\.aired)
        let after = (run.lastIndex { $0.watched } ?? -1) + 1
        let next = run[after...].first { !$0.watched }
        let count = run.filter(\.watched).count
        return TitleProgress(
            airedEpisodes: run.count,
            nextEpisodeCode: next?.code,
            nextEpisodeId: next?.id,
            nextEpisodeName: next?.name,
            percentComplete: count * 100 / run.count,
            primaryTitle: "Severance",
            remainingMinutes: 0,
            titleId: titleId,
            watchedEpisodes: count)
    }

    static func page(watched: Set<Int64> = [], status: LibraryEntry.Status? = nil) -> TitlePage {
        TitlePage(title: title(status), progress: progress(watched: watched), seasons: seasons(watched: watched))
    }
}

extension Optional where Wrapped == SeasonsResponse {
    /// The episodes ticked, by id.
    var ticked: Set<Int64> {
        Set((self?.seasons ?? []).flatMap(\.episodes).filter(\.watched).map(\.id))
    }
}
