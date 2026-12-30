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
    /// One of several to choose between, and the one chosen: ticked, in a
    /// submenu's items.
    var isChosen = false
    /// Said small under the title: a submenu's current choice.
    var detail: String?
    /// What a submenu holds: it opens rather than acts.
    var choices: [TitleMenuItem] = []
    var action: () -> Void = {}
}

/// A long press's menu and preview, and a tap on the preview opens the title,
/// as in Photos (#220).
///
/// UIKit's context menu rather than SwiftUI's `.contextMenu(menuItems:preview:)`:
/// SwiftUI gives no way to act on a tap on the preview, so that tap only
/// closed the menu.
///
/// Where the interaction lives: SwiftUI draws a row or poster without a view
/// of its own, so a view placed behind it never receives a touch. Each title
/// leaves a clear anchor view behind it to mark where it is, and one
/// interaction on the enclosing scroll view (the List's collection view, or
/// the grid's scroll view) is shared by all of them: a long press opens the
/// menu of the anchor under the finger. The scroll view is an ancestor of
/// whatever is touched, so the long press reaches it, while taps, swipes and
/// scrolling stay with SwiftUI.
///
/// Always applied, with no menu while selecting, rather than added and taken
/// away: swapping modifiers would give every row a new identity on entering
/// selection, reloading the posters and skipping the selection marks'
/// transition.
struct TitleContextMenu<Preview: View>: ViewModifier {
    let isEnabled: Bool
    /// The lifted shape's corners: a card's or a poster's.
    var cornerRadius: CGFloat = TitleContextMenuMetrics.cardCornerRadius
    let items: () -> [TitleMenuItem]
    /// What a tap on the preview does: open the title.
    let open: () -> Void
    @ViewBuilder let preview: () -> Preview
    /// Whether the title's picture is lifted out of it: the title itself is
    /// hidden meanwhile, as UIKit hides a view it lifts (#297). Left on
    /// screen, it showed through under the lifting picture, its pressed
    /// tint included, and the text read twice.
    @State private var isLifted = false

    func body(content: Content) -> some View {
        content
            .opacity(isLifted ? 0 : 1)
            .background {
                MenuAnchor(
                    menu: TitleMenu(
                        isEnabled: isEnabled,
                        cornerRadius: cornerRadius,
                        items: items,
                        open: open,
                        preview: { AnyView(preview()) },
                        setLifted: { lifted in
                            var instant = Transaction()
                            instant.disablesAnimations = true
                            withTransaction(instant) { isLifted = lifted }
                        }
                    )
                )
            }
    }
}

enum TitleContextMenuMetrics {
    /// A list card's corners, as `PressableCardStyle` draws them.
    static let cardCornerRadius: CGFloat = 10
    /// A poster's corners.
    static let posterCornerRadius: CGFloat = 8
}

/// Everything one title's menu needs, handed to UIKit.
private struct TitleMenu {
    let isEnabled: Bool
    let cornerRadius: CGFloat
    let items: () -> [TitleMenuItem]
    let open: () -> Void
    let preview: () -> AnyView
    /// Hides the title while its picture is lifted, and shows it again.
    let setLifted: (Bool) -> Void
}

private struct MenuAnchor: UIViewRepresentable {
    let menu: TitleMenu

    func makeUIView(context: Context) -> MenuAnchorView {
        let view = MenuAnchorView()
        view.menu = menu
        return view
    }

    func updateUIView(_ view: MenuAnchorView, context: Context) {
        view.menu = menu
    }

    static func dismantleUIView(_ view: MenuAnchorView, coordinator: ()) {
        view.leaveRegistry()
    }
}

/// Marks where a title is; never touched itself.
private final class MenuAnchorView: UIView {
    var menu: TitleMenu?
    /// Held strongly: the registry lives as long as any title in its scroll
    /// view does.
    private var registry: MenuRegistry?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isUserInteractionEnabled = false
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil {
            leaveRegistry()
        } else if registry == nil, let scrollView = enclosingScrollView() {
            let registry = MenuRegistry.of(scrollView)
            registry.anchors.add(self)
            self.registry = registry
        }
    }

    func leaveRegistry() {
        registry?.remove(self)
        registry = nil
    }

    /// Whether the title is really on screen. A list keeps cells waiting for
    /// reuse as hidden subviews, still in the window and still at their last
    /// place, which can be right under a new row after the results change.
    var isShown: Bool {
        guard window != nil else { return false }
        var view: UIView? = self
        while let current = view, !(current is UIScrollView) {
            if current.isHidden || current.alpha < 0.01 { return false }
            view = current.superview
        }
        return true
    }

    private func enclosingScrollView() -> UIScrollView? {
        var view = superview
        while let current = view {
            if let scrollView = current as? UIScrollView { return scrollView }
            view = current.superview
        }
        return nil
    }
}

/// The one context menu interaction of a scroll view, and the titles in it.
@MainActor
private final class MenuRegistry: NSObject, UIContextMenuInteractionDelegate {
    let anchors = NSHashTable<MenuAnchorView>.weakObjects()
    private weak var scrollView: UIScrollView?
    private weak var interaction: UIContextMenuInteraction?
    /// The anchor whose menu is open.
    private weak var active: MenuAnchorView?
    /// The picture that lifts, taken as the menu opens and reused as it
    /// closes: by then the window holds the menu's blur as well. An image,
    /// so each preview gets a fresh view of its own.
    private var snapshot: UIImage?
    /// Hides the pressed title once its picture is over it. The closure, not
    /// the anchor: a reused cell's anchor may stand for another title by the
    /// time the menu ends, and the closure writes to the title it came from.
    private var liftedSetter: ((Bool) -> Void)?
    /// Shows the hidden title again; set while one is hidden.
    private var restoreLifted: (() -> Void)?
    /// The configuration of the interaction under way. The end of an earlier
    /// one, finishing late, must not give back or forget a newer one's title.
    private var current: UIContextMenuConfiguration?

    /// The scroll view's registry, made and installed on first use.
    static func of(_ scrollView: UIScrollView) -> MenuRegistry {
        if let existing = scrollView.interactions
            .compactMap({ ($0 as? UIContextMenuInteraction)?.delegate as? MenuRegistry })
            .first {
            return existing
        }
        // An interaction whose registry has gone would only compete with
        // the new one for the long press.
        for stale in scrollView.interactions
        where (stale as? UIContextMenuInteraction).map({ $0.delegate == nil }) == true {
            scrollView.removeInteraction(stale)
        }
        let registry = MenuRegistry()
        let interaction = UIContextMenuInteraction(delegate: registry)
        registry.scrollView = scrollView
        registry.interaction = interaction
        scrollView.addInteraction(interaction)
        return registry
    }

    /// Takes a title out; the last one out takes the interaction with it.
    func remove(_ anchor: MenuAnchorView) {
        anchors.remove(anchor)
        // A turn later, so a list whose rows are only being swapped (new
        // results, a reused cell) keeps its interaction. Held strongly until
        // then: the anchors that held the registry are gone.
        Task { @MainActor in
            guard self.anchors.allObjects.isEmpty,
                  let scrollView = self.scrollView, let interaction = self.interaction
            else { return }
            scrollView.removeInteraction(interaction)
        }
    }

    func contextMenuInteraction(
        _ interaction: UIContextMenuInteraction,
        configurationForMenuAtLocation location: CGPoint
    ) -> UIContextMenuConfiguration? {
        guard let view = interaction.view,
              let anchor = anchors.allObjects.first(where: { anchor in
                  anchor.isShown
                      && anchor.bounds.contains(anchor.convert(location, from: view))
              }),
              let menu = anchor.menu, menu.isEnabled
        else { return nil }
        active = anchor
        // Of the scroll view's content only, so no bar or glass over it comes
        // along.
        let rect = anchor.convert(anchor.bounds, to: view)
        snapshot = UIGraphicsImageRenderer(bounds: rect).image { _ in
            view.drawHierarchy(in: view.bounds, afterScreenUpdates: false)
        }
        // A title still hidden from an earlier press is given back first.
        restoreLifted?()
        restoreLifted = nil
        liftedSetter = menu.setLifted
        let configuration = UIContextMenuConfiguration(
            identifier: nil,
            // UIKit calls both on the main thread; the SDK does not say so in
            // their types. The registry is main-actor bound, so Sendable.
            previewProvider: { [weak self] in
                MainActor.assumeIsolated { self?.previewController() }
            },
            actionProvider: { [weak self] _ in
                MainActor.assumeIsolated { self?.activeMenu() }
            }
        )
        current = configuration
        return configuration
    }

    /// A tap on the preview: the title opens as the preview pops away, as a
    /// photo does in Photos. Opened at once rather than once the pop has
    /// finished, so the two animations run together, not one after another.
    func contextMenuInteraction(
        _ interaction: UIContextMenuInteraction,
        willPerformPreviewActionForMenuWith configuration: UIContextMenuConfiguration,
        animator: any UIContextMenuInteractionCommitAnimating
    ) {
        animator.preferredCommitStyle = .pop
        active?.menu?.open()
    }

    /// Lets go of the picture once the menu has gone.
    func contextMenuInteraction(
        _ interaction: UIContextMenuInteraction,
        willEndFor configuration: UIContextMenuConfiguration,
        animator: (any UIContextMenuInteractionAnimating)?
    ) {
        // By identity: the configuration itself is not Sendable.
        let ended = ObjectIdentifier(configuration)
        if let animator {
            animator.addCompletion { [weak self] in
                MainActor.assumeIsolated { self?.release(ended) }
            }
        } else {
            release(ended)
        }
    }

    private func release(_ ended: ObjectIdentifier) {
        guard let current, ObjectIdentifier(current) == ended else { return }
        self.current = nil
        restoreLifted?()
        restoreLifted = nil
        liftedSetter = nil
        snapshot = nil
        active = nil
    }

    func contextMenuInteraction(
        _ interaction: UIContextMenuInteraction,
        configuration: UIContextMenuConfiguration,
        highlightPreviewForItemWithIdentifier identifier: any NSCopying
    ) -> UITargetedPreview? {
        guard let preview = targetedPreview() else { return nil }
        // Hidden only now, as the picture goes over it (#297): a highlight
        // that has started always ends with willEndFor, while a press that
        // turns into a tap or a scroll may never get this far.
        if restoreLifted == nil, let setLifted = liftedSetter {
            setLifted(true)
            restoreLifted = { setLifted(false) }
        }
        return preview
    }

    func contextMenuInteraction(
        _ interaction: UIContextMenuInteraction,
        configuration: UIContextMenuConfiguration,
        dismissalPreviewForItemWithIdentifier identifier: any NSCopying
    ) -> UITargetedPreview? {
        targetedPreview()
    }

    private func previewController() -> UIViewController? {
        guard let menu = active?.menu else { return nil }
        let controller = UIHostingController(rootView: menu.preview())
        // The card's own height, at its fixed width.
        controller.sizingOptions = .preferredContentSize
        controller.view.backgroundColor = .secondarySystemGroupedBackground
        return controller
    }

    private func activeMenu() -> UIMenu? {
        guard let menu = active?.menu else { return nil }
        // Each run between dividers is a group of its own, as SwiftUI's
        // Divider made one.
        var groups: [[TitleMenuItem]] = []
        for item in menu.items() {
            if item.startsGroup || groups.isEmpty {
                groups.append([item])
            } else {
                groups[groups.count - 1].append(item)
            }
        }
        let children: [UIMenuElement] = groups.map { group in
            UIMenu(options: .displayInline, children: group.map(Self.element))
        }
        return UIMenu(children: children)
    }

    private static func element(_ item: TitleMenuItem) -> UIMenuElement {
        guard !item.choices.isEmpty else { return action(item) }
        return UIMenu(
            title: item.title,
            subtitle: item.detail,
            image: UIImage(systemName: item.systemImage),
            options: .singleSelection,
            children: item.choices.map(Self.action)
        )
    }

    private static func action(_ item: TitleMenuItem) -> UIAction {
        var attributes: UIMenuElement.Attributes = []
        if item.isDone { attributes.insert(.disabled) }
        if item.isDestructive { attributes.insert(.destructive) }
        let action = item.action
        return UIAction(
            title: item.title,
            image: UIImage(systemName: item.systemImage),
            attributes: attributes,
            state: item.isChosen ? .on : .off
        ) { _ in
            MainActor.assumeIsolated { action() }
        }
    }

    /// What lifts and grows into the preview, and what it shrinks back
    /// into: a picture of the card or poster as it was on screen, its card
    /// colour included, which the list draws behind the row.
    private func targetedPreview() -> UITargetedPreview? {
        // Not when the title has left the screen meanwhile (a status change
        // that moved it out of a filter): UIKit then fades the menu instead.
        guard let anchor = active, anchor.isShown, let snapshot else { return nil }
        let parameters = UIPreviewParameters()
        parameters.backgroundColor = .clear
        parameters.visiblePath = UIBezierPath(
            roundedRect: anchor.bounds, cornerRadius: anchor.menu?.cornerRadius ?? 0)
        let picture = UIImageView(image: snapshot)
        picture.frame = anchor.bounds
        let target = UIPreviewTarget(
            container: anchor, center: CGPoint(x: anchor.bounds.midX, y: anchor.bounds.midY))
        return UITargetedPreview(view: picture, parameters: parameters, target: target)
    }
}
