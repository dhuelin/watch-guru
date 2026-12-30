import SwiftUI
import UIKit
import WatchGuruAPI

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
        /// What was done, for the system's own Undo ("Undo Mark watched").
        var action = ""
        /// False for a note: no button, nothing to take back.
        var undoable = true
        /// A note that something did not work, drawn as an error.
        var isError = false
        /// Does again what was refused; nil for no such button.
        var retry: (@MainActor () async -> Void)?
        /// Run if the banner goes and nothing was taken back.
        var kept: (@MainActor () -> Void)?
        /// The change is made only once the banner has gone, whatever takes it
        /// away: see ``UndoCenter/hold(_:then:undo:)``.
        var held = false
        /// What was refused, to tell a second refusal of it from another.
        var about: String?
        /// The title it was about, if it says so.
        var title = ""
        /// Whether it waits to be closed, as it was when it came up.
        var stays = false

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
    /// Refusals to tell once the banner that holds something back has gone.
    @ObservationIgnored private var afterHeld: [@MainActor () -> Void] = []
    /// Notes to show, one after the other, once the banner on screen has gone:
    /// it holds something back, or tells of a refusal.
    @ObservationIgnored private var waitingNotes: [Offer] = []

    /// Whether a banner waits to be dismissed or replaced instead of going on
    /// its own: a timed control is one that a person who uses VoiceOver,
    /// Switch Control, AssistiveTouch or the largest text sizes may never
    /// reach. iOS does not say whether Voice Control is on.
    static var staysUntilDismissed: Bool {
        UIAccessibility.isVoiceOverRunning || UIAccessibility.isSwitchControlRunning
            || UIAccessibility.isAssistiveTouchRunning
            || UIApplication.shared.preferredContentSizeCategory.isAccessibilityCategory
    }

    /// How long the banner stays otherwise. Long enough to read and reach.
    private static let shownFor: Duration = .seconds(6)
    /// One with a Retry says more, and what it says is news.
    private static let refusalShownFor: Duration = .seconds(10)
    /// Offers kept for shake after their banner has gone. Older ones drop.
    private static let kept = 20

    /// Offers to take back something just done.
    ///
    /// - Parameters:
    ///   - message: what was done, already localised ("Marked S02E03 watched").
    ///   - action: its name, for the system's Undo on shake.
    ///   - kept: run once the banner has gone by itself or was dismissed, so
    ///     what was done stands; not when another banner takes its place.
    ///   - undo: puts it back and says whether that worked. Runs at most once.
    func offer(
        _ message: String,
        action: String = String(localized: "Mark watched"),
        kept: (@MainActor () -> Void)? = nil,
        undo: @escaping @MainActor () async -> Bool
    ) {
        let offer = Offer(message: message, action: action, kept: kept)
        actions[offer.id] = undo

        if let undoManager {
            let id = offer.id
            undoManager.registerUndo(withTarget: self) { center in
                MainActor.assumeIsolated { center.perform(id) }
            }
            // Short, as the system alert puts "Undo" in front of it.
            undoManager.setActionName(action)
            registered.append(id)
        }
        // Not over a refusal: in a run of ticks the next one to be accepted
        // would take away the word about the one that was not, and its Retry
        // (#414). Shake still undoes this one.
        if current?.retry == nil {
            var spoken = AttributedString(UndoMessages.undoable(message))
            // VoiceOver is still reading the button that was pressed.
            spoken.accessibilitySpeechAnnouncementPriority = .high
            AccessibilityNotification.Announcement(spoken).post()
            show(offer)
        }
        trim()
    }

    /// Offers to take back something that cannot be put back once it is done:
    /// a deleted viewing takes its rating and note with it (#457). So it is
    /// done only when the banner has gone, and Undo has nothing to repair.
    ///
    /// Not for shake, which would still offer it after that. Shown over a
    /// refusal too: without the banner there would be no way back.
    ///
    /// - Parameters:
    ///   - finish: does it. Run once, unless `undo` was.
    ///   - undo: puts the screen back.
    func hold(
        _ message: String,
        then finish: @escaping @MainActor () -> Void,
        undo: @escaping @MainActor () -> Void
    ) {
        let offer = Offer(message: message, kept: finish, held: true)
        actions[offer.id] = {
            undo()
            return true
        }
        var spoken = AttributedString(UndoMessages.undoable(message))
        spoken.accessibilitySpeechAnnouncementPriority = .high
        AccessibilityNotification.Announcement(spoken).post()
        show(offer)
    }

    /// Does what the banner still holds back: the screen it was asked on, or
    /// the app, is going away.
    func settle() {
        if let current, current.held { hide(current.id) }
    }

    private func finish(_ gone: Offer) {
        // An undo takes its action before it hides the banner.
        guard gone.held, actions.removeValue(forKey: gone.id) != nil else { return }
        gone.kept?()
    }

    /// Says something was done that has nothing to undo ("Recommended to 3
    /// people", #244): the same banner, without its Undo, rather than an
    /// alert to dismiss.
    func notify(_ message: String) {
        AccessibilityNotification.Announcement(message).post()
        note(Offer(message: message, undoable: false))
    }

    /// Shows a banner with nothing to answer, in its turn: over a refusal it
    /// would take the word about that change away, and its Retry (#562), and
    /// over a deletion the chance to undo it.
    private func note(_ offer: Offer) {
        guard let current, current.held || current.retry != nil else { return show(offer) }
        waitingNotes.append(offer)
    }

    /// Says that the server would not take a change (#414), and offers to
    /// make it again. The screen has gone back to what it was, which without
    /// a word looks like a tap that never happened.
    ///
    /// While another refusal is still on screen the two become one, about
    /// both: a second message in place of the first would hide that change,
    /// and its Retry with it.
    ///
    /// - Parameters:
    ///   - code: the one episode it was about, or nil.
    ///   - title: its series, or the title it was about, where the screen in
    ///     front does not say so.
    ///   - retry: makes the change again, if it is still to be made.
    func refused(_ code: String?, of title: String = "", retry: @escaping @MainActor () async -> Void) {
        // Taking its place would do what the banner on screen holds back, and
        // end the chance to undo it.
        if let current, current.held {
            afterHeld.append { [weak self] in self?.refused(code, of: title, retry: retry) }
            return
        }
        var code = code
        var title = title
        var again = retry
        if let earlier = current, let first = earlier.retry {
            if earlier.about != UndoMessages.refused(code, of: title) {
                code = nil
                if earlier.title != title { title = "" }
            }
            again = {
                // Both now, in the order they were made; neither waits for
                // the server to answer the other.
                let one = Task { await first() }
                let two = Task { await retry() }
                await one.value
                await two.value
            }
        }
        var spoken = AttributedString(String(
            localized: "\(UndoMessages.refused(code, of: title, spoken: true)) You can try again."))
        // VoiceOver is still reading the button that was pressed.
        spoken.accessibilitySpeechAnnouncementPriority = .high
        AccessibilityNotification.Announcement(spoken).post()
        UINotificationFeedbackGenerator().notificationOccurred(.error)
        let message = UndoMessages.refused(code, of: title)
        show(Offer(message: message, undoable: false, isError: true, retry: again, about: message, title: title))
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
           undoManager.undoActionName == current?.action {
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
                self.note(Offer(message: note, undoable: false, isError: true))
            }
        }
    }

    /// Takes the banner away without undoing anything.
    func hide(_ id: UUID) {
        guard let gone = current, gone.id == id else { return }
        current = nil
        hideTask?.cancel()
        if gone.held {
            finish(gone)
        } else if actions[id] != nil {
            // An undo takes its action before it hides the banner.
            gone.kept?()
        }
        let refusals = afterHeld
        afterHeld = []
        for tell in refusals { tell() }
        if current == nil, !waitingNotes.isEmpty { show(waitingNotes.removeFirst()) }
    }

    /// Forgets every offer: on sign-out, so the next person on a shared
    /// phone cannot shake away the last one's marks.
    func reset() {
        undoManager?.removeAllActions(withTarget: self)
        actions = [:]
        registered = []
        afterHeld = []
        waitingNotes = []
        hideTask?.cancel()
        current = nil
    }

    private func show(_ offer: Offer) {
        let replaced = current
        var offer = offer
        offer.stays = Self.staysUntilDismissed
        current = offer
        if let replaced { finish(replaced) }
        hideTask?.cancel()
        guard !offer.stays else { return }
        hideTask = Task { [weak self] in
            try? await Task.sleep(for: offer.retry == nil ? Self.shownFor : Self.refusalShownFor)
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

    @Environment(\.dynamicTypeSize) private var typeSize

    /// The banner on one line, or as tall as its words need (#414): it has
    /// to be readable to the end, in German and at the largest text size too.
    var body: some View {
        Group {
            if typeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .top, spacing: 8) {
                        words.padding(.top, 10)
                        dismiss
                    }
                    // A row of its own: a word this large needs all of it.
                    action
                }
            } else if offer.isError || (offer.undoable && offer.stays) {
                // Undo and a button to close leave the words too little of
                // one line on a small phone.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) {
                        icon
                        words
                        action
                        dismiss
                    }
                    HStack(alignment: .top, spacing: 12) {
                        icon.frame(minHeight: 44)
                        VStack(alignment: .leading, spacing: 0) {
                            words.frame(minHeight: 44)
                            action
                        }
                        dismiss
                    }
                }
            } else {
                HStack(spacing: 12) {
                    icon
                    words
                    action
                    dismiss
                }
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, 8)
        .padding(.vertical, 4)
        .frame(minHeight: 52)
        // A capsule while it is one line high, and no egg when it is more.
        .floatingGlass(in: RoundedRectangle(cornerRadius: 26, style: .continuous), fallbackShadow: 12)
        .accessibilityElement(children: .contain)
        // VoiceOver's scrub gesture and a named action, since the swipe
        // below is not something VoiceOver can perform.
        .accessibilityAction(.escape) { center.hide(offer.id) }
        .accessibilityAction(named: Text("Close")) { center.hide(offer.id) }
        // Swiping the banner down dismisses it, like a notification.
        .gesture(
            DragGesture(minimumDistance: 12).onEnded { value in
                if value.translation.height > 20 { center.hide(offer.id) }
            }
        )
    }

    private var icon: some View {
        Image(systemName: offer.isError ? "exclamationmark.circle.fill" : "checkmark.circle.fill")
            .foregroundStyle(offer.isError ? Color.negative : Color.accentColor)
            .accessibilityHidden(true)
    }

    private var words: some View {
        Text(offer.message)
            .font(.subheadline)
            .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// Undo or Retry, or nothing for a note.
    @ViewBuilder private var action: some View {
        if offer.undoable {
            Button("Undo") { center.undoFromBanner(offer.id) }
                // One word: never broken in the middle, neither for want of
                // room beside the message nor on a row of its own.
                .lineLimit(1)
                .minimumScaleFactor(typeSize.isAccessibilitySize ? 0.7 : 1)
                .fixedSize(horizontal: !typeSize.isAccessibilitySize, vertical: false)
                .modifier(BannerAction())
        } else if offer.retry != nil {
            Button("Retry") { center.retryFromBanner(offer) }
                .modifier(BannerAction())
        }
    }

    @ViewBuilder private var dismiss: some View {
        // Also beside Undo when the banner does not go on its own: a swipe
        // is no way out for everyone who needs it to stay.
        if !offer.undoable || offer.stays {
            Button {
                center.hide(offer.id)
            } label: {
                Image(systemName: "xmark")
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .foregroundStyle(Color.textSecondary)
            .accessibilityLabel("Close")
        }
    }
}

private struct BannerAction: ViewModifier {
    func body(content: Content) -> some View {
        content
            .font(.subheadline.weight(.semibold))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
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

    /// The same for the last aired episode of a series, whose card then
    /// leaves Up Next: it says why (#482).
    static func caughtUp(_ code: String, of title: String) -> String {
        String(localized: "Marked \(EpisodePlace.short(code)) watched. You're all caught up on \(title).")
    }

    /// "Marked 8 episodes of Severance watched".
    static func marked(count: Int, of title: String) -> String {
        title.isEmpty
            ? String(localized: "Marked \(count) episodes watched")
            : String(localized: "Marked \(count) episodes of \(title) watched")
    }

    /// What was marked, when that put the series in the library too (#491).
    static func adding(_ message: String) -> String {
        String(localized: "\(message). Added to your library.")
    }

    /// What VoiceOver says, for a message with a full stop of its own or none.
    static func undoable(_ message: String) -> String {
        let message = message.hasSuffix(".") ? String(message.dropLast()) : message
        return String(localized: "\(message). Undo is available.")
    }

    /// "Put Severance on hold", for a series taken off Up Next (#458).
    static func setAside(_ title: String, as status: UpdateWatchlistItem.Status) -> String {
        status == .dropped
            ? String(localized: "Dropped \(title)")
            : String(localized: "Put \(title) on hold")
    }

    static func setAsideAction(_ status: UpdateWatchlistItem.Status) -> String {
        status == .dropped ? String(localized: "Drop") : String(localized: "Put on hold")
    }

    /// "Your change to S2 E3 could not be applied.", with the series or film
    /// where the screen in front does not say which, or with neither "Your
    /// change could not be applied." Applied, not saved: a change that waits for a
    /// connection is called saved (docs/DESIGN.md, "Changes made offline").
    static func refused(_ code: String?, of title: String = "", spoken: Bool = false) -> String {
        let place = code.map { spoken ? EpisodePlace.spoken($0) : EpisodePlace.short($0) } ?? ""
        let what = [title, place].filter { !$0.isEmpty }.joined(separator: " · ")
        guard !what.isEmpty else { return String(localized: "Your change could not be applied.") }
        return String(localized: "Your change to \(what) could not be applied.")
    }
}
