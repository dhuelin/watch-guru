import SwiftUI

/// Liquid Glass on iOS 26 and later (#233), the material it replaces before.
///
/// Things that float over content (the undo banner, the sync line, a button
/// on a poster) become glass, as the system's own controls did on iOS 26;
/// on iOS 17 and 18 they keep the frosted material and shadow they had.
extension View {
    /// A floating element's background: glass, or the material before it.
    ///
    /// - Parameters:
    ///   - interactive: for a control: the glass reacts to the touch.
    ///   - fallbackShadow: the shadow under the material on iOS 17 and 18.
    ///     Glass draws its own edge, so it gets none.
    @ViewBuilder
    func floatingGlass(
        in shape: some Shape, interactive: Bool = false, fallbackShadow: CGFloat = 0
    ) -> some View {
        if #available(iOS 26, *) {
            glassEffect(interactive ? .regular.interactive() : .regular, in: shape)
        } else {
            background(.regularMaterial, in: shape)
                .shadow(color: .black.opacity(fallbackShadow > 0 ? 0.12 : 0), radius: fallbackShadow, y: 4)
        }
    }

    /// The tab bar shrinks to its selected tab while scrolling down and
    /// comes back on scrolling up, as in Music and TV on iOS 26.
    @ViewBuilder
    func tabBarMinimizesOnScroll() -> some View {
        if #available(iOS 26, *) {
            tabBarMinimizeBehavior(.onScrollDown)
        } else {
            self
        }
    }

    /// Artwork carries on, mirrored and blurred, under the sidebar and the
    /// bars beside it, as headers do in TV and Music on iOS 26.
    @ViewBuilder
    func extendsUnderBars() -> some View {
        if #available(iOS 26, *) {
            backgroundExtensionEffect()
        } else {
            self
        }
    }
}
