import SwiftUI

/// The poster a title was opened from grows into its detail screen, and
/// shrinks back into it on the way back (#221), the way a trip opens in the
/// SBB app. iOS 18's zoom transition; on iOS 17 the usual push. Since #300
/// only for a title opened from its long-press preview; a tap slides.
///
/// The source and the destination meet by an id within a namespace that the
/// list screen owns, so each screen pairs its own cards with its own pushes.
///
/// The card says which title it is (`zoomSource`), and its poster is what
/// grows (`zoomArtwork`), as a cover does in TV and a photo in Photos (#246):
/// growing the whole card stretched its text and its pressed tint along with
/// it. The two are split because the card knows the title and the poster is
/// deep inside a row or a cell that does not.
extension View {
    /// Marks the card a title opens from; its poster, marked with
    /// `zoomArtwork()`, is where the zoom starts.
    func zoomSource(id: some Hashable, in namespace: Namespace.ID) -> some View {
        environment(\.zoomAnchor, ZoomAnchor(id: AnyHashable(id), namespace: namespace))
    }

    /// The artwork that grows into the detail screen, for the card around it
    /// marked with `zoomSource`. No effect outside such a card.
    func zoomArtwork(cornerRadius: CGFloat = TitleContextMenuMetrics.posterCornerRadius) -> some View {
        modifier(ZoomArtwork(cornerRadius: cornerRadius))
    }

    /// The detail screen, grown out of the poster marked with the same id.
    ///
    /// Only for a title opened from its long-press preview (#300), where the
    /// preview grows into the screen as a photo does in Photos. A plain tap
    /// pushes with the standard slide instead, as Notes and Mail do, because
    /// only that push can be swiped back from anywhere on the screen; the
    /// zoom goes back only from the edge or with a swipe down.
    @ViewBuilder
    func zoomTransition(from id: some Hashable, in namespace: Namespace.ID, enabled: Bool = true) -> some View {
        if enabled, #available(iOS 18, *) {
            navigationTransition(.zoom(sourceID: AnyHashable(id), in: namespace))
        } else {
            self
        }
    }
}

/// Which title a card is, for the poster inside it.
struct ZoomAnchor {
    let id: AnyHashable
    let namespace: Namespace.ID
}

extension EnvironmentValues {
    @Entry var zoomAnchor: ZoomAnchor?
}

private struct ZoomArtwork: ViewModifier {
    let cornerRadius: CGFloat
    @Environment(\.zoomAnchor) private var anchor

    func body(content: Content) -> some View {
        if #available(iOS 18, *), let anchor {
            content.matchedTransitionSource(id: anchor.id, in: anchor.namespace) { source in
                source.clipShape(.rect(cornerRadius: cornerRadius))
            }
        } else {
            content
        }
    }
}
