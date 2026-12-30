import SwiftUI
import WatchGuruAPI

/// How each watch status is drawn.
///
/// One place, because the status appears on every library row, every search
/// result already in the library, and every detail screen. Colour is never the
/// only signal — each status carries an SF Symbol and a label too, for
/// colour-blind users and because a coloured dot with no legend is a puzzle.
struct WatchStatusStyle {
    /// The status's colour role, for the icon.
    let color: Color
    let symbol: String
    let label: LocalizedStringKey

    /// What the label's text is drawn in.
    ///
    /// Not always `color`. Completed and On hold keep their colour on the
    /// icon and put the word in secondary, so the accent of Watching stays the
    /// only coloured text in a row. Their colours (`Color.positive`,
    /// `.caution`) would pass AA as text too; system green and orange, which
    /// they replace, measured about 2.0:1.
    let textColor: Color

    init(color: Color, symbol: String, label: LocalizedStringKey, textColor: Color? = nil) {
        self.color = color
        self.symbol = symbol
        self.label = label
        self.textColor = textColor ?? color
    }
}

extension WatchlistItemResponse.Status {

    /// `WATCHING` is the only status wearing the accent colour. A library where
    /// five statuses compete for attention answers nothing; the question the
    /// screen exists to answer is "what am I in the middle of".
    var style: WatchStatusStyle {
        switch self {
        case .watchlist:
            WatchStatusStyle(color: .textSecondary, symbol: "bookmark", label: "Watchlist")
        case .watching:
            WatchStatusStyle(color: .accentColor, symbol: "play.circle.fill", label: "Watching")
        case .completed:
            WatchStatusStyle(
                color: .positive, symbol: "checkmark.circle.fill", label: "Watched", textColor: .textSecondary)
        case .onHold:
            WatchStatusStyle(
                color: .caution, symbol: "pause.circle", label: "On hold", textColor: .textSecondary)
        case .dropped:
            WatchStatusStyle(color: .textSecondary, symbol: "xmark.circle", label: "Dropped")
        // A status the server learned about after this build (#438).
        case .unknownDefaultOpenApi:
            WatchStatusStyle(color: .textSecondary, symbol: "bookmark", label: "In your library")
        }
    }
}
