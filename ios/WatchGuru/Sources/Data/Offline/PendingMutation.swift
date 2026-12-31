import Foundation

/// A change the user made that the server has not accepted yet.
///
/// Only changes worth surviving a relaunch are here. Reads are not queued — a
/// search that failed offline is repeated by the user, not replayed behind
/// their back.
///
/// Every one is safe to replay, which matters because the app cannot tell "the
/// server never saw it" from "the server saw it and the reply was lost". Most
/// are idempotent by nature — unmarking an episode twice is unmarking it.
/// Logging a viewing is not: a second one is a *rewatch*, which is a real thing
/// people record. Those carry a `clientRef` the server files the viewing under,
/// so replaying a send that did arrive returns that same viewing instead of
/// inventing a second one.
enum PendingMutation: Codable, Equatable, Sendable {

    /// - Parameter watchedAt: when the user actually watched it. Carried rather
    ///   than recomputed on replay — sending "now" when the train reaches
    ///   signal would file three episodes watched last night as watched this
    ///   morning, which is wrong on the history screen and in the streak.
    ///
    /// - Parameter clientRef: names the viewing to the server. Optional only so
    ///   that anything queued by an older build still decodes — dropping the
    ///   queue on upgrade would lose exactly the marks this layer exists to
    ///   keep. Those replay as they used to.
    case markEpisodeWatched(id: Int64, episodeId: Int64, titleId: Int64, watchedAt: Date, clientRef: String?)

    /// A film the user logged, possibly for a past date.
    ///
    /// Never collapsed with anything: two viewings of one film are a film and
    /// its rewatch, which is a thing people do on purpose. Hence a target built
    /// from the reference rather than the title.
    case logFilmWatched(id: Int64, titleId: Int64, watchedAt: Date, clientRef: String)

    /// - Parameter undo: true when this takes back a mark made by mistake: a
    ///   sync may then still bring a viewing of the episode (#479). Optional
    ///   so that anything queued by an older build still decodes.
    case unmarkEpisode(id: Int64, episodeId: Int64, undo: Bool? = nil)
    /// - Parameter titleId: the series, so Up Next can leave it out while
    ///   this waits (#412). Optional only so that a catch-up queued by an
    ///   older build still decodes.
    /// - Parameter watchedAt: when the user marked it, as for a single
    ///   episode. Nil only for one queued by an older build, which goes out
    ///   as it used to: dated when it arrives.
    case markWatchedUpTo(id: Int64, episodeId: Int64, titleId: Int64?, watchedAt: Date? = nil)
    /// - Parameter watchedAt: as for `markWatchedUpTo`.
    case markSeasonWatched(id: Int64, titleId: Int64, seasonNumber: Int, watchedAt: Date? = nil)
    /// - Parameter forceStatus: true for a quick status (#159), which must
    ///   win over an entry already in the library. Optional so that anything
    ///   queued by an older build still decodes; those keep the server's
    ///   "leave an existing entry alone".
    case addToLibrary(id: Int64, providerId: Int64, titleType: String, status: String?, forceStatus: Bool?)
    /// - Parameter rating: 0 to 10, or nil to leave it alone. Carried because
    ///   a rating queued offline is otherwise dropped on replay — the mutation
    ///   would be sent with only its status and quietly forget what the user
    ///   actually chose.
    /// - Parameter clearRating: true when the user took their rating back.
    ///   Optional so that anything queued by an older build still decodes.
    case updateLibraryItem(id: Int64, itemId: Int64, status: String?, rating: Double?, clearRating: Bool?)
    case removeFromLibrary(id: Int64, itemId: Int64)

    /// What the user thought of an episode, from a log sheet that has closed
    /// (#439): the mood by its raw value. Says everything about the latest
    /// viewing, so a later one simply replaces it.
    case reviewEpisode(id: Int64, episodeId: Int64, rating: Int?, mood: String?, note: String?)

    /// Monotonic, assigned on enqueue.
    ///
    /// Replay is strictly in this order: marking an episode and then unmarking
    /// it must not arrive the other way round, or the library ends up in a
    /// state the user never asked for.
    var id: Int64 {
        switch self {
        case .markEpisodeWatched(let id, _, _, _, _),
             .logFilmWatched(let id, _, _, _),
             .unmarkEpisode(let id, _, _),
             .markWatchedUpTo(let id, _, _, _),
             .markSeasonWatched(let id, _, _, _),
             .addToLibrary(let id, _, _, _, _),
             .updateLibraryItem(let id, _, _, _, _),
             .removeFromLibrary(let id, _),
             .reviewEpisode(let id, _, _, _, _):
            return id
        }
    }

    /// For a mark of one episode: the viewing it records.
    var episodeMark: (episodeId: Int64, watchedAt: Date, clientRef: String?)? {
        if case .markEpisodeWatched(_, let episodeId, _, let watchedAt, let clientRef) = self {
            (episodeId, watchedAt, clientRef)
        } else {
            nil
        }
    }

    /// Whether this marks several episodes at once. Such a mark only takes
    /// what is still unwatched, so a second one adds to the first instead of
    /// replacing it (#696).
    var marksRange: Bool {
        switch self {
        case .markWatchedUpTo, .markSeasonWatched: true
        default: false
        }
    }

    /// What a mark has dealt with on Up Next (#412).
    struct Watched: Equatable, Sendable {
        /// The series. Nil only for a catch-up queued by a build that did not
        /// keep it.
        var titleId: Int64?
        /// The one episode marked; nil for a mark that covers a range, where
        /// only the server knows which episodes it took.
        var episodeId: Int64?
        /// The episode a catch-up went up to, for one without a series.
        var upTo: Int64?

        /// Whether a card of Up Next shows something this mark has dealt with.
        func covers(titleId cardTitleId: Int64, episodeId cardEpisodeId: Int64) -> Bool {
            if let episodeId { return cardEpisodeId == episodeId }
            if let titleId { return cardTitleId == titleId }
            return cardEpisodeId == upTo
        }
    }

    /// What this change marks watched, if it marks anything (#412).
    ///
    /// Up Next leaves out a series while one of these waits, and for a moment
    /// after it was sent: the list in hand was made without it, and tapping
    /// the episode it still offers would be a second viewing. For a mark of
    /// one episode that is the card offering that episode; for a catch-up or
    /// a whole season it is the series' card whatever it offers.
    var watched: Watched? {
        switch self {
        case .markEpisodeWatched(_, let episodeId, let titleId, _, _):
            Watched(titleId: titleId, episodeId: episodeId)
        case .markWatchedUpTo(_, let episodeId, let titleId, _):
            Watched(titleId: titleId, upTo: episodeId)
        case .markSeasonWatched(_, let titleId, _, _):
            Watched(titleId: titleId)
        default:
            nil
        }
    }

    /// Whether "not found" means this change did not happen.
    ///
    /// For an unmark or a removal the thing being gone is what the user asked
    /// for. For a mark or an add it means the server no longer knows the
    /// episode or the title, and what the user did is recorded nowhere.
    var missedWhenGone: Bool {
        switch self {
        case .markEpisodeWatched, .logFilmWatched, .markWatchedUpTo, .markSeasonWatched, .addToLibrary: true
        // A review whose viewing is gone was taken back with it.
        case .unmarkEpisode, .updateLibraryItem, .removeFromLibrary, .reviewEpisode: false
        }
    }

    /// This change, with whatever an earlier one on the same target said that
    /// this one leaves alone (#412).
    ///
    /// Only a change to a library entry has such parts (a status, a rating),
    /// and the undo of a mark: behind an unmark that waits, it takes back the
    /// mark and leaves the episode unwatched, as the user had said before.
    /// Every other change says everything about its target and simply
    /// replaces what waited. A rating made in a tunnel used to be lost when
    /// the status was changed after it.
    func carrying(_ earlier: PendingMutation) -> PendingMutation {
        if case .unmarkEpisode(let id, let episodeId, true) = self,
           case .unmarkEpisode(_, _, let undo) = earlier, undo != true {
            return .unmarkEpisode(id: id, episodeId: episodeId)
        }
        guard case .updateLibraryItem(let id, let itemId, let status, let rating, let clearRating) = self,
              case .updateLibraryItem(_, _, let earlierStatus, let earlierRating, let earlierClear) = earlier
        else { return self }
        // A rating and taking a rating back are one answer to "what is the
        // rating": whichever this change says, or else what waited.
        let saysRating = rating != nil || clearRating == true
        return .updateLibraryItem(
            id: id,
            itemId: itemId,
            status: status ?? earlierStatus,
            rating: saysRating ? rating : earlierRating,
            clearRating: saysRating ? clearRating : earlierClear
        )
    }

    /// The thing this acts on, used to collapse redundant work.
    var target: String {
        switch self {
        case .markEpisodeWatched(_, let episodeId, _, _, _): "episode:\(episodeId)"
        case .logFilmWatched(_, _, _, let clientRef): "film-viewing:\(clientRef)"
        case .unmarkEpisode(_, let episodeId, _): "episode:\(episodeId)"
        // Not collapsible against single-episode marks: it covers a range, and
        // sharing their target would drop marks it does not include.
        case .markWatchedUpTo(_, let episodeId, _, _): "up-to:\(episodeId)"
        // A range too, so never collapsed with a single mark either way.
        case .markSeasonWatched(_, let titleId, let seasonNumber, _): "season:\(titleId):\(seasonNumber)"
        case .addToLibrary(_, let providerId, let titleType, _, _): "library:\(titleType):\(providerId)"
        case .updateLibraryItem(_, let itemId, _, _, _): "item:\(itemId)"
        case .removeFromLibrary(_, let itemId): "item:\(itemId)"
        case .reviewEpisode(_, let episodeId, _, _, _): "review:\(episodeId)"
        }
    }
}
