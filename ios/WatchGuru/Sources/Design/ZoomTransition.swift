import SwiftUI

/// The card a title was opened from grows into its detail screen, and
/// shrinks back into it on the way back (#221), the way a trip opens in the
/// SBB app. iOS 18's zoom transition; on iOS 17 the usual push.
///
/// The source and the destination meet by an id within a namespace that the
/// list screen owns, so each screen pairs its own cards with its own pushes.
extension View {
    /// Marks the card a title opens from.
    ///
    /// - Parameters:
    ///   - background: drawn under the card while it grows, for a row whose
    ///     card colour is the list's row background rather than its own.
    ///   - cornerRadius: the card's corners, so the zoom starts from its shape.
    @ViewBuilder
    func zoomSource(
        id: some Hashable, in namespace: Namespace.ID, background: Color? = nil, cornerRadius: CGFloat = 12
    ) -> some View {
        if #available(iOS 18, *) {
            matchedTransitionSource(id: id, in: namespace) { source in
                source
                    .background(background ?? .clear)
                    .clipShape(.rect(cornerRadius: cornerRadius))
            }
        } else {
            self
        }
    }

    /// The detail screen, grown out of the card marked with the same id.
    @ViewBuilder
    func zoomTransition(from id: some Hashable, in namespace: Namespace.ID) -> some View {
        if #available(iOS 18, *) {
            navigationTransition(.zoom(sourceID: id, in: namespace))
        } else {
            self
        }
    }
}
