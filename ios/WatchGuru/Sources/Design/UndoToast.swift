import SwiftUI
import UIKit

/// Undo for marking episodes watched (#224).
///
/// A mark is one tap or a full swipe, so a slip is easy, and before this the
/// only way back was to open the title and find the episode. Two ways to undo,
/// both like Mail:
///
/// - a short banner, "Marked S02E03 watched · Undo", over the current tab;
/// - the system undo: shake, three-finger swipe, ⌘Z on a keyboard. Each offer
///   is registered with the window's `UndoManager`, which `RootView` hands in.
///
/// One centre for the app, held by `Session`, so a mark on any screen offers
/// its undo in the same place. After an undo every screen reloads through
/// `onUndone`, which bumps `watchRevision`.
@Observable
@MainActor
final class UndoCenter {

    struct Offer: Identifiable, Equatable {
        let id = UUID()
        let message: String

        static func == (a: Offer, b: Offer) -> Bool { a.id == b.id }
    }

    /// The banner on screen, or nil.
    private(set) var current: Offer?

    /// The window's undo manager, for shake and ⌘Z. Weak: the window owns it.
    @ObservationIgnored weak var undoManager: UndoManager?
    /// Run after an undo, so open screens reload.
    @ObservationIgnored var onUndone: (() -> Void)?

    /// Undo actions not yet used, by offer. An action runs once, whether from
    /// the banner or from shake, and is then forgotten.
    @ObservationIgnored private var actions: [UUID: @MainActor () async -> Void] = [:]
    @ObservationIgnored private var hideTask: Task<Void, Never>?

    /// How long the banner stays. Long enough to read and reach; with
    /// VoiceOver on it stays until the next offer or a tap, since a timed
    /// control is one a VoiceOver user may never reach.
    private static let shownFor: Duration = .seconds(6)

    /// Offers to take back something just done.
    ///
    /// - Parameters:
    ///   - message: what was done, already localised ("Marked S02E03 watched").
    ///   - undo: puts it back. Runs at most once.
    func offer(_ message: String, undo: @escaping @MainActor () async -> Void) {
        let offer = Offer(message: message)
        actions[offer.id] = undo
        current = offer

        if let undoManager {
            let id = offer.id
            undoManager.registerUndo(withTarget: self) { center in
                MainActor.assumeIsolated { center.perform(id) }
            }
            undoManager.setActionName(message)
        }

        AccessibilityNotification.Announcement(
            String(localized: "\(message). Undo is available.")
        ).post()

        hideTask?.cancel()
        guard !UIAccessibility.isVoiceOverRunning else { return }
        hideTask = Task { [weak self] in
            try? await Task.sleep(for: Self.shownFor)
            guard !Task.isCancelled else { return }
            self?.hide(offer.id)
        }
    }

    /// Undoes one offer, if it has not been undone already.
    func perform(_ id: UUID) {
        guard let action = actions.removeValue(forKey: id) else { return }
        hide(id)
        Task {
            await action()
            onUndone?()
            AccessibilityNotification.Announcement(String(localized: "Undone")).post()
        }
    }

    /// Takes the banner away without undoing anything.
    func hide(_ id: UUID) {
        guard current?.id == id else { return }
        current = nil
    }
}

extension View {

    /// The undo banner at the bottom of a tab, above the tab bar and any ad.
    func undoBanner() -> some View {
        modifier(UndoBannerModifier())
    }
}

private struct UndoBannerModifier: ViewModifier {

    @Environment(Session.self) private var session

    func body(content: Content) -> some View {
        content.overlay(alignment: .bottom) {
            if let offer = session.undo.current {
                UndoBanner(offer: offer, center: session.undo)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 12)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.snappy, value: session.undo.current)
    }
}

private struct UndoBanner: View {

    let offer: UndoCenter.Offer
    let center: UndoCenter

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "checkmark.circle.fill")
                .foregroundStyle(Color.accentColor)
                .accessibilityHidden(true)
            Text(offer.message)
                .font(.subheadline)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button("Undo") { center.perform(offer.id) }
                .font(.subheadline.weight(.semibold))
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .padding(.vertical, 4)
        .background(.regularMaterial, in: Capsule())
        .shadow(color: .black.opacity(0.12), radius: 12, y: 4)
        .accessibilityElement(children: .contain)
        // Swiping the banner down dismisses it, like a notification.
        .gesture(
            DragGesture(minimumDistance: 12).onEnded { value in
                if value.translation.height > 20 { center.hide(offer.id) }
            }
        )
    }
}

/// The banner's words, one place for both screens that mark.
enum UndoMessages {

    /// "Marked S02E03 of Severance watched".
    static func marked(_ code: String, of title: String) -> String {
        title.isEmpty
            ? String(localized: "Marked \(code) watched")
            : String(localized: "Marked \(code) of \(title) watched")
    }

    /// "Marked 8 episodes of Severance watched".
    static func marked(count: Int, of title: String) -> String {
        if count == 1 {
            return title.isEmpty
                ? String(localized: "Marked 1 episode watched")
                : String(localized: "Marked 1 episode of \(title) watched")
        }
        return title.isEmpty
            ? String(localized: "Marked \(count) episodes watched")
            : String(localized: "Marked \(count) episodes of \(title) watched")
    }
}
