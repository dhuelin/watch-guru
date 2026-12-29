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
        /// False for a note: no button, nothing to take back.
        var undoable = true
        /// A note that something did not work, drawn as an error.
        var isError = false
        /// Does again what was refused; nil for no such button.
        var retry: (@MainActor () async -> Void)?

        static func == (a: Offer, b: Offer) -> Bool { a.id == b.id }
    }

    /// The banner on screen, or nil.
    private(set) var current: Offer?

    /// The window's undo manager, for shake and ⌘Z. Weak: the window owns it.
    @ObservationIgnored weak var undoManager: UndoManager?
    /// Run after an undo, so open screens reload.
    @ObservationIgnored var onUndone: (() -> Void)?

    /// Undo actions not yet used, by offer. An action runs once, whether from
    /// the banner or from shake, and is then forgotten. Returns whether
    /// everything was put back.
    @ObservationIgnored private var actions: [UUID: @MainActor () async -> Bool] = [:]
    /// Offers in the order they were registered with the undo manager, so the
    /// banner can undo through it when its offer is the newest, and the
    /// manager's stack never holds a step that does nothing.
    @ObservationIgnored private var registered: [UUID] = []
    @ObservationIgnored private var hideTask: Task<Void, Never>?

    /// How long the banner stays. Long enough to read and reach; with
    /// VoiceOver or Switch Control on it stays until dismissed or replaced,
    /// since a timed control is one those users may never reach.
    private static let shownFor: Duration = .seconds(6)
    /// Offers kept for shake after their banner has gone. Older ones drop.
    private static let kept = 20

    /// Offers to take back something just done.
    ///
    /// - Parameters:
    ///   - message: what was done, already localised ("Marked S02E03 watched").
    ///   - undo: puts it back and says whether that worked. Runs at most once.
    func offer(_ message: String, undo: @escaping @MainActor () async -> Bool) {
        let offer = Offer(message: message)
        actions[offer.id] = undo

        if let undoManager {
            let id = offer.id
            undoManager.registerUndo(withTarget: self) { center in
                MainActor.assumeIsolated { center.perform(id) }
            }
            // Short, as the system alert puts "Undo" in front of it.
            undoManager.setActionName(String(localized: "Mark watched"))
            registered.append(id)
        }
        AccessibilityNotification.Announcement(
            String(localized: "\(message). Undo is available.")
        ).post()
        show(offer)
        trim()
    }

    /// Says something was done that has nothing to undo ("Recommended to 3
    /// people", #244): the same banner, without its Undo, rather than an
    /// alert to dismiss.
    func notify(_ message: String) {
        AccessibilityNotification.Announcement(message).post()
        show(Offer(message: message, undoable: false))
    }

    /// Says that the server would not take a change (#414), and offers to
    /// make it again. The screen has gone back to what it was, which without
    /// a word looks like a tap that never happened.
    func refused(_ message: String, retry: @escaping @MainActor () async -> Void) {
        AccessibilityNotification.Announcement(message).post()
        UINotificationFeedbackGenerator().notificationOccurred(.error)
        show(Offer(message: message, undoable: false, isError: true, retry: retry))
    }

    /// The banner's Retry.
    func retryFromBanner(_ offer: Offer) {
        hide(offer.id)
        guard let retry = offer.retry else { return }
        Task { await retry() }
    }

    /// The banner's Undo: through the undo manager when this is its newest
    /// step, so shake afterwards does not offer it again; directly otherwise.
    func undoFromBanner(_ id: UUID) {
        // Only when the top step is really ours: typing a note in the log
        // sheet registers with the same manager, and undoing that instead
        // would leave the episode marked.
        if registered.last == id, let undoManager, undoManager.canUndo,
           !undoManager.isUndoing, !undoManager.isRedoing,
           undoManager.undoActionName == String(localized: "Mark watched") {
            undoManager.undo()
        } else {
            perform(id)
        }
    }

    /// Undoes one offer, if it has not been undone already.
    func perform(_ id: UUID) {
        registered.removeAll { $0 == id }
        guard let action = actions.removeValue(forKey: id) else { return }
        hide(id)
        Task {
            let worked = await action()
            onUndone?()
            if worked {
                AccessibilityNotification.Announcement(String(localized: "Undone")).post()
            } else {
                let note = String(localized: "Couldn't undo that. Try again from the title.")
                AccessibilityNotification.Announcement(note).post()
                show(Offer(message: note, undoable: false, isError: true))
            }
        }
    }

    /// Takes the banner away without undoing anything.
    func hide(_ id: UUID) {
        guard current?.id == id else { return }
        current = nil
        hideTask?.cancel()
    }

    /// Forgets every offer: on sign-out, so the next person on a shared
    /// phone cannot shake away the last one's marks.
    func reset() {
        undoManager?.removeAllActions(withTarget: self)
        actions = [:]
        registered = []
        hideTask?.cancel()
        current = nil
    }

    private func show(_ offer: Offer) {
        current = offer
        hideTask?.cancel()
        guard !UIAccessibility.isVoiceOverRunning, !UIAccessibility.isSwitchControlRunning else { return }
        hideTask = Task { [weak self] in
            try? await Task.sleep(for: Self.shownFor)
            guard !Task.isCancelled else { return }
            self?.hide(offer.id)
        }
    }

    /// Keeps the newest offers: those shake can still reach, and the one on
    /// screen. One with no undo manager to reach it goes once its banner has.
    private func trim() {
        if registered.count > Self.kept { registered.removeFirst(registered.count - Self.kept) }
        var keep = Set(registered)
        if let current { keep.insert(current.id) }
        actions = actions.filter { keep.contains($0.key) }
    }
}

extension View {

    /// The undo banner at the bottom of a tab or sheet, above the tab bar and
    /// any ad. An inset rather than an overlay, so the last rows and a
    /// screen's own bottom banner (the catch-up offer) move up out of its way.
    func undoBanner() -> some View {
        modifier(UndoBannerModifier())
    }
}

private struct UndoBannerModifier: ViewModifier {

    @Environment(Session.self) private var session
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .bottom, spacing: 0) {
            if let offer = session.undo.current {
                UndoBanner(offer: offer, center: session.undo)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 8)
                    .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? .easeInOut(duration: 0.2) : .snappy, value: session.undo.current)
    }
}

private struct UndoBanner: View {

    let offer: UndoCenter.Offer
    let center: UndoCenter

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: offer.isError ? "exclamationmark.circle.fill" : "checkmark.circle.fill")
                .foregroundStyle(offer.isError ? Color.negative : Color.accentColor)
                .accessibilityHidden(true)
            Text(offer.message)
                .font(.subheadline)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
            if offer.undoable {
                Button("Undo") { center.undoFromBanner(offer.id) }
                    .font(.subheadline.weight(.semibold))
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            } else {
                if offer.retry != nil {
                    Button("Retry") { center.retryFromBanner(offer) }
                        .font(.subheadline.weight(.semibold))
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                Button {
                    center.hide(offer.id)
                } label: {
                    Image(systemName: "xmark")
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .foregroundStyle(.secondary)
                .accessibilityLabel("Dismiss")
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .padding(.vertical, 4)
        .frame(minHeight: 52)
        .floatingGlass(in: Capsule(), fallbackShadow: 12)
        .accessibilityElement(children: .contain)
        // VoiceOver's scrub gesture and a named action, since the swipe
        // below is not something VoiceOver can perform.
        .accessibilityAction(.escape) { center.hide(offer.id) }
        .accessibilityAction(named: Text("Dismiss")) { center.hide(offer.id) }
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

    /// "Marked S2 E3 of Severance watched", from the server's code.
    static func marked(_ code: String, of title: String) -> String {
        let code = EpisodePlace.short(code)
        return title.isEmpty
            ? String(localized: "Marked \(code) watched")
            : String(localized: "Marked \(code) of \(title) watched")
    }

    /// "Marked 8 episodes of Severance watched".
    static func marked(count: Int, of title: String) -> String {
        title.isEmpty
            ? String(localized: "Marked \(count) episodes watched")
            : String(localized: "Marked \(count) episodes of \(title) watched")
    }

    /// "S2 E3 couldn't be saved.", or without an episode "Your change
    /// couldn't be saved."
    static func refused(_ code: String?) -> String {
        guard let code else { return String(localized: "Your change couldn't be saved.") }
        return String(localized: "\(EpisodePlace.short(code)) couldn't be saved.")
    }
}
