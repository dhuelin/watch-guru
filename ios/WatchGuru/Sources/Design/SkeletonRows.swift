import SwiftUI

/// Placeholder rows shown while a list loads for the first time.
///
/// Shaped like the rows they stand in for, so the screen does not jump when
/// the real ones arrive, and so a slow first load reads as "your list is on its
/// way" rather than a spinner in the middle of nothing. Only for a first load:
/// a refresh keeps the rows the user is already looking at.
struct SkeletonList: View {
    var rows = 6
    /// The width of the real rows' poster, or nil for lists whose rows carry
    /// no artwork, such as one title's quizzes.
    var posterWidth: CGFloat? = 48
    /// A round picture in place of the poster, for lists of people.
    var people = false
    var style: Style = .plain

    enum Style { case plain, insetGrouped }

    var body: some View {
        list
            .scrollDisabled(true)
            .allowsHitTesting(false)
            // One element for VoiceOver, not six unlabelled shapes.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("Loading"))
    }

    @ViewBuilder
    private var list: some View {
        let content = List(0..<rows, id: \.self) { _ in
            SkeletonRow(posterWidth: posterWidth, person: people)
                // Plain rows draw a background of their own, which shows as
                // a white block where the skeleton sits on a tinted screen.
                .listRowBackground(style == .plain ? Color.clear : nil)
        }
        switch style {
        case .plain: content.listStyle(.plain)
        case .insetGrouped: content.listStyle(.insetGrouped)
        }
    }
}

struct SkeletonRow: View {
    var posterWidth: CGFloat? = 48
    /// A round picture in place of the poster.
    var person = false
    /// Off inside a larger placeholder that pulses as a whole.
    var pulses = true

    var body: some View {
        HStack(spacing: 12) {
            if person {
                Circle().frame(width: 40, height: 40)
            } else if let posterWidth {
                RoundedRectangle(cornerRadius: 8)
                    .aspectRatio(Artwork.posterAspectRatio, contentMode: .fit)
                    .frame(width: posterWidth)
            }
            VStack(alignment: .leading, spacing: 8) {
                RoundedRectangle(cornerRadius: 4)
                    .frame(maxWidth: 180, maxHeight: 14)
                RoundedRectangle(cornerRadius: 4)
                    .frame(maxWidth: 110, maxHeight: 10)
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(.quaternary) // a11y: glyph
        .padding(.vertical, 4)
        .modifier(OptionalPulse(on: pulses))
    }
}

/// Placeholder rows for one section of a list whose rest is already there.
struct SkeletonRows: View {
    let rows: Int
    var people = false

    var body: some View {
        // One "Loading" for VoiceOver, not one a row.
        ForEach(0..<rows, id: \.self) { index in
            SkeletonRow(person: people)
                .skeletonAccessibility()
                .accessibilityHidden(index > 0)
        }
    }
}

/// Settings, a connection or a quiz while it loads: a paragraph, then rows
/// with something at their end.
struct FormSkeleton: View {
    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Block(height: 12)
                    Block(width: 200, height: 12)
                }
                .padding(.vertical, 4)
                .skeletonPulse()
            }
            Section {
                ForEach(0..<4, id: \.self) { _ in
                    HStack {
                        Block(width: 160, height: 14)
                        Spacer()
                        RoundedRectangle(cornerRadius: 14).frame(width: 48, height: 28)
                    }
                    .skeletonPulse()
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollDisabled(true)
        .foregroundStyle(.quaternary) // a11y: glyph
        .skeletonAccessibility()
    }
}

/// A shelf of posters while it loads, in the columns of the one it stands in for.
struct SkeletonPosterGrid: View {
    let columns: [GridItem]
    let spacing: CGFloat
    /// As the shelf it stands in for, or the posters would jump.
    var top: CGFloat = 4

    var body: some View {
        LazyVGrid(columns: columns, alignment: .leading, spacing: spacing) {
            ForEach(0..<9, id: \.self) { _ in
                VStack(alignment: .leading, spacing: 6) {
                    RoundedRectangle(cornerRadius: 8)
                        .aspectRatio(Artwork.posterAspectRatio, contentMode: .fit)
                    RoundedRectangle(cornerRadius: 3)
                        .frame(height: 12)
                        .padding(.trailing, 16)
                }
            }
        }
        .padding([.horizontal, .bottom])
        .padding(.top, top)
        .foregroundStyle(.quaternary) // a11y: glyph
        .skeletonPulse()
        .skeletonAccessibility()
    }
}

private struct OptionalPulse: ViewModifier {
    let on: Bool

    func body(content: Content) -> some View {
        if on { content.skeletonPulse() } else { content }
    }
}

extension View {
    /// The slow pulse every placeholder shares: says "still working" without
    /// the motion that Reduce Motion asks to be spared.
    func skeletonPulse() -> some View { modifier(SkeletonPulse()) }

    /// One element for VoiceOver, not a dozen unlabelled shapes.
    func skeletonAccessibility() -> some View {
        allowsHitTesting(false)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("Loading"))
    }
}

private struct SkeletonPulse: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dimmed = false

    func body(content: Content) -> some View {
        content
            .opacity(dimmed ? 0.5 : 1)
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) {
                    dimmed = true
                }
            }
    }
}

/// A rounded grey block, the unit every placeholder is drawn with.
private struct Block: View {
    var width: CGFloat?
    var height: CGFloat
    var radius: CGFloat = 4

    var body: some View {
        RoundedRectangle(cornerRadius: radius, style: .continuous)
            .frame(maxWidth: width ?? .infinity)
            .frame(height: height)
    }
}

/// The title screen while it loads (#333), drawn on the real header's
/// measurements (`TitleHeader`): the backdrop band, a centred poster pulled
/// up over it, centred title and facts lines, the main button, then
/// episode-sized rows. Nothing moves when the title lands.
struct TitleDetailSkeleton: View {
    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                Rectangle()
                    .frame(height: Artwork.backdropHeight)
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .aspectRatio(Artwork.posterAspectRatio, contentMode: .fit)
                    .frame(width: 140)
                    // As the real poster: negative padding, not an offset,
                    // so the space it leaves is taken back too.
                    .padding(.top, -150)
                VStack(spacing: 8) {
                    Block(width: 220, height: 24)
                    Block(width: 150, height: 12)
                }
                .padding(.top, 14)
                Block(height: 50, radius: 25)
                    .padding(.horizontal, 16)
                    .padding(.top, 24)
                VStack(spacing: 12) {
                    ForEach(0..<4, id: \.self) { _ in
                        SkeletonRow(pulses: false)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 24)
            }
            .frame(maxWidth: .infinity)
        }
        .scrollDisabled(true)
        .foregroundStyle(.quaternary) // a11y: glyph
        .skeletonPulse()
        .skeletonAccessibility()
        .screenBackground()
        .readableWidth()
    }
}

/// A profile while it loads (#333), own or a friend's: avatar and name, a
/// strip of stat tiles, then rows (feed cards or settings).
struct ProfileSkeleton: View {
    var rows = 4

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 14) {
                    Circle().frame(width: 60, height: 60)
                    VStack(alignment: .leading, spacing: 8) {
                        Block(width: 160, height: 18)
                        Block(width: 100, height: 12)
                    }
                    Spacer(minLength: 0)
                }
                StatTilesSkeleton(count: 3)
                VStack(spacing: 12) {
                    ForEach(0..<rows, id: \.self) { _ in
                        SkeletonRow(pulses: false)
                    }
                }
            }
            .padding()
        }
        .scrollDisabled(true)
        .foregroundStyle(.quaternary) // a11y: glyph
        .skeletonPulse()
        .skeletonAccessibility()
    }
}

/// Statistics while they load (#333): the big hours figure, then tiles.
struct StatsSkeleton: View {
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                // Where the period picker sits, at a segmented control's height.
                Block(height: 32, radius: 9)
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .frame(height: 150)
                StatTilesSkeleton(count: 3)
                Block(height: 120, radius: 16)
            }
            .padding()
        }
        .scrollDisabled(true)
        .foregroundStyle(.quaternary) // a11y: glyph
        .skeletonPulse()
        .skeletonAccessibility()
        .readableWidth()
    }
}

private struct StatTilesSkeleton: View {
    let count: Int

    var body: some View {
        HStack(spacing: 12) {
            ForEach(0..<count, id: \.self) { _ in
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .frame(height: 72)
            }
        }
    }
}
