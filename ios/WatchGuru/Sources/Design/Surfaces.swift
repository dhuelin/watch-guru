import SwiftUI

/// The screen and card colours.
///
/// Named colours in the asset catalog, each with a light and a dark value, so
/// screens use a role and dark mode comes with it. They are the same tones as
/// Android's `background` and card roles: a violet-tinted screen with cards one
/// step lighter on it. Each also has an Increase Contrast variant, where the
/// screen goes a step darker (black in dark mode) so the cards stand apart
/// from it more than the gentle default does.
extension Color {
    static let screenBackground = Color("ScreenBackground")
    static let cardBackground = Color("CardBackground")
    /// Text and icons drawn on a fill of the accent: white on the deep
    /// violet of light mode, a dark violet on the pale one of dark mode,
    /// where white would all but vanish.
    static let onAccent = Color("OnAccent")

    /// Status colours that can carry text. System green, orange and red read
    /// well as a glyph but measure 2.0 to 3.2:1 as text on the light screen,
    /// under the 4.5:1 WCAG AA asks for; these are darker in light mode and
    /// lighter in dark, with stronger Increase Contrast variants.
    /// tools/check-accessibility.py measures them.
    static let positive = Color("Positive")
    static let caution = Color("Caution")
    static let negative = Color("Negative")

    /// Words that matter less than the title above them: a date, a place, a
    /// count. The system's `.secondary` measures 3.3:1 on the light screen;
    /// this is 6:1, and stronger with Increase Contrast.
    static let textSecondary = Color("TextSecondary")
    /// The outline of a control that is not on: the ring to tick, a chip, an
    /// empty star. 3:1 or more, which is what a shape needs to be seen.
    static let controlOutline = Color("ControlOutline")

    /// Fills under white text, such as swipe actions: the light-mode status
    /// values in both themes, 6.5:1 with white. System orange and red give
    /// white text 2.2 and 3.6:1.
    static let cautionFill = Color(red: 0x9A / 255, green: 0x44 / 255, blue: 0)
    static let negativeFill = Color(red: 0xB3 / 255, green: 0x26 / 255, blue: 0x1E / 255)
}

extension View {

    /// A list of cards on the tinted background.
    ///
    /// Inset-grouped, so each `CardRow` is a rounded card with a gap above
    /// and below it, and a swipe action is clipped to the card's corners
    /// rather than running the width of the screen.
    ///
    /// `spacing` is the gap between cards: 10 for cards of differing kinds,
    /// 6 for a run of same-height title rows, where a tighter rhythm reads
    /// as one list (SBB's connections are 5 apart).
    func cardList(spacing: CGFloat = 10) -> some View {
        self
            .listStyle(.insetGrouped)
            .listSectionSpacing(spacing)
            .scrollContentBackground(.hidden)
            .background(Color.screenBackground)
    }

    /// A screen whose background is the tinted one, for a list that is not
    /// made of cards.
    func screenBackground() -> some View {
        self
            .scrollContentBackground(.hidden)
            .background(Color.screenBackground)
    }
}

private struct RoomyLineLimit: ViewModifier {
    @Environment(\.dynamicTypeSize) private var typeSize

    func body(content: Content) -> some View {
        content.lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
    }
}

extension View {
    /// One line, so rows stay one height; three at the accessibility sizes,
    /// where one line holds a word or two and reading it matters more.
    func roomyLineLimit() -> some View {
        modifier(RoomyLineLimit())
    }
}

/// One row of a `cardList()`: its own section, which is what draws it as a
/// separate card.
struct CardRow<Content: View>: View {
    /// Drawn in the accent's tint instead of the card colour: the selected
    /// row of a list with its detail beside it. The card's own background
    /// covers the list's selection highlight, so the card has to show it.
    var highlighted = false
    @ViewBuilder let content: Content

    var body: some View {
        Section {
            content
        }
        .listRowBackground(
            Color.cardBackground
                .overlay(highlighted ? Color.accentColor.opacity(0.18) : .clear)
        )
    }
}

/// A whole card that darkens while a finger is on it, for a `Button` that
/// fills a `CardRow` and opens the next screen.
///
/// A `NavigationLink` row is drawn by the list's cell, and the card's own
/// background covers the cell's highlight, so a tap gave no sign until the
/// next screen slid in. A button with its own style gets its own pressed
/// state. Pair it with `.listRowInsets(EdgeInsets())` and
/// `TitleRowMetrics.padding` inside the label, so the tint reaches the card's
/// edges, and with `navigationDestination(item:)` for where it goes. No
/// disclosure chevron: the whole card is the target, as in SBB's list.
struct PressableCardStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle())
            .background(
                Color.primary.opacity(configuration.isPressed ? 0.10 : 0),
                // The inset-grouped card's own corners, so the tint does not
                // show square corners past it.
                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
            )
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

/// The sizes every same-height title row shares, so Library and Search line
/// up row for row.
///
/// A row is a 2:3 poster 56 wide (84 tall) beside three lines that are
/// always there, each one line high, so a long name, a film without
/// progress or a title not yet added never makes one row taller than the
/// next. 12 above and below gives a 108pt card, the height of an SBB
/// connection.
enum TitleRowMetrics {
    static let posterWidth: CGFloat = 56
    static let accessibilityPosterWidth: CGFloat = 96
    static let padding = EdgeInsets(top: 12, leading: 12, bottom: 12, trailing: 12)
    static let lineSpacing: CGFloat = 6
}

extension View {

    /// Keeps a scrolling screen's content to a readable column on a wide
    /// screen, centred, with the background still running edge to edge.
    ///
    /// On an iPad a title screen or the statistics pushed full width put a
    /// progress bar 1,000 points long under a line of text at the other end.
    /// A phone is narrower than the limit, so nothing changes there.
    func readableWidth(_ maxWidth: CGFloat = 760) -> some View {
        modifier(ReadableWidth(maxWidth: maxWidth))
    }
}

private struct ReadableWidth: ViewModifier {
    let maxWidth: CGFloat

    func body(content: Content) -> some View {
        GeometryReader { proxy in
            content.contentMargins(
                .horizontal,
                max(0, (proxy.size.width - maxWidth) / 2),
                for: .scrollContent
            )
        }
    }
}
