import SwiftUI
import UIKit

/// One item of a title's long-press menu.
struct TitleMenuItem {
    let title: String
    let systemImage: String
    /// The state the title is already in: shown ticked, and cannot be chosen.
    var isDone = false
    var isDestructive = false
    /// Drawn after a divider, as removal is.
    var startsGroup = false
    let action: () -> Void
}

/// A long press's menu and preview, and a tap on the preview opens the title,
/// as in Photos (#220).
///
/// UIKit's context menu rather than SwiftUI's `.contextMenu(menuItems:preview:)`:
/// SwiftUI gives no way to act on a tap on the preview, so that tap only
/// closed the menu.
///
/// The interaction sits on a clear view behind the content. SwiftUI draws the
/// row without views of its own, so touches land on that view, and the
/// content's buttons still get their taps through the hosting view's
/// recognisers; only a long press is the menu's.
///
/// Always applied, with no menu while selecting, rather than added and taken
/// away: swapping modifiers would give every row a new identity on entering
/// selection, reloading the posters and skipping the selection marks'
/// transition.
struct TitleContextMenu<Preview: View>: ViewModifier {
    let isEnabled: Bool
    /// The lifted shape's corners: a card's or a poster's.
    var cornerRadius: CGFloat = 12
    let items: () -> [TitleMenuItem]
    /// What a tap on the preview does: open the title.
    let open: () -> Void
    @ViewBuilder let preview: () -> Preview

    func body(content: Content) -> some View {
        content.background {
            ContextMenuHost(
                isEnabled: isEnabled,
                cornerRadius: cornerRadius,
                items: items,
                open: open,
                preview: { AnyView(preview()) }
            )
        }
    }
}

private struct ContextMenuHost: UIViewRepresentable {
    let isEnabled: Bool
    let cornerRadius: CGFloat
    let items: () -> [TitleMenuItem]
    let open: () -> Void
    let preview: () -> AnyView

    func makeCoordinator() -> Coordinator { Coordinator(host: self) }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .clear
        view.addInteraction(UIContextMenuInteraction(delegate: context.coordinator))
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.host = self
    }

    @MainActor
    final class Coordinator: NSObject, UIContextMenuInteractionDelegate {
        var host: ContextMenuHost

        init(host: ContextMenuHost) {
            self.host = host
        }

        func contextMenuInteraction(
            _ interaction: UIContextMenuInteraction,
            configurationForMenuAtLocation location: CGPoint
        ) -> UIContextMenuConfiguration? {
            guard host.isEnabled else { return nil }
            let host = host
            return UIContextMenuConfiguration(
                identifier: nil,
                // UIKit calls both on the main thread; the SDK does not say
                // so in their types.
                previewProvider: {
                    MainActor.assumeIsolated {
                        let controller = UIHostingController(rootView: host.preview())
                        // The card's own height, at its fixed width.
                        controller.sizingOptions = .preferredContentSize
                        controller.view.backgroundColor = .secondarySystemGroupedBackground
                        return controller
                    }
                },
                actionProvider: { _ in
                    MainActor.assumeIsolated { Self.menu(host.items()) }
                }
            )
        }

        /// A tap on the preview: the preview pops away and the title opens,
        /// as a photo does in Photos.
        func contextMenuInteraction(
            _ interaction: UIContextMenuInteraction,
            willPerformPreviewActionForMenuWith configuration: UIContextMenuConfiguration,
            animator: any UIContextMenuInteractionCommitAnimating
        ) {
            animator.preferredCommitStyle = .pop
            let open = host.open
            animator.addCompletion {
                MainActor.assumeIsolated { open() }
            }
        }

        func contextMenuInteraction(
            _ interaction: UIContextMenuInteraction,
            configuration: UIContextMenuConfiguration,
            highlightPreviewForItemWithIdentifier identifier: any NSCopying
        ) -> UITargetedPreview? {
            targetedPreview(interaction)
        }

        func contextMenuInteraction(
            _ interaction: UIContextMenuInteraction,
            configuration: UIContextMenuConfiguration,
            dismissalPreviewForItemWithIdentifier identifier: any NSCopying
        ) -> UITargetedPreview? {
            targetedPreview(interaction)
        }

        /// What lifts and grows into the preview: a picture of the row or
        /// poster. The clear view itself would lift as an empty shape, since
        /// SwiftUI draws the content in the view around it.
        private func targetedPreview(_ interaction: UIContextMenuInteraction) -> UITargetedPreview? {
            guard let view = interaction.view, view.window != nil else { return nil }
            let parameters = UIPreviewParameters()
            parameters.visiblePath = UIBezierPath(roundedRect: view.bounds, cornerRadius: host.cornerRadius)
            guard let container = view.superview,
                  let snapshot = container.resizableSnapshotView(
                    from: view.frame, afterScreenUpdates: false, withCapInsets: .zero)
            else {
                return UITargetedPreview(view: view, parameters: parameters)
            }
            snapshot.frame = view.bounds
            let target = UIPreviewTarget(container: view, center: CGPoint(x: view.bounds.midX, y: view.bounds.midY))
            return UITargetedPreview(view: snapshot, parameters: parameters, target: target)
        }

        private static func menu(_ items: [TitleMenuItem]) -> UIMenu {
            // Each run between dividers is a group of its own, as SwiftUI's
            // Divider made one.
            var groups: [[TitleMenuItem]] = []
            for item in items {
                if item.startsGroup || groups.isEmpty {
                    groups.append([item])
                } else {
                    groups[groups.count - 1].append(item)
                }
            }
            let children: [UIMenuElement] = groups.map { group in
                UIMenu(options: .displayInline, children: group.map(action))
            }
            return UIMenu(children: children)
        }

        private static func action(_ item: TitleMenuItem) -> UIAction {
            var attributes: UIMenuElement.Attributes = []
            if item.isDone { attributes.insert(.disabled) }
            if item.isDestructive { attributes.insert(.destructive) }
            return UIAction(
                title: item.title,
                image: UIImage(systemName: item.systemImage),
                attributes: attributes
            ) { _ in item.action() }
        }
    }
}
