import SwiftUI

/// Placeholder rows shown while a list loads for the first time.
///
/// Shaped like the rows they stand in for, so the screen does not jump when
/// the real ones arrive, and so a slow first load reads as "your list is on its
/// way" rather than a spinner in the middle of nothing. Only for a first load:
/// a refresh keeps the rows the user is already looking at.
struct SkeletonList: View {
    var rows = 6
    /// Off for lists whose rows carry no artwork, such as History.
    var showsPoster = true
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
            SkeletonRow(showsPoster: showsPoster)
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
    let showsPoster: Bool
    /// Off inside a larger placeholder that pulses as a whole.
    var pulses = true

    var body: some View {
        HStack(spacing: 12) {
            if showsPoster {
                RoundedRectangle(cornerRadius: 8)
                    .aspectRatio(Artwork.posterAspectRatio, contentMode: .fit)
                    .frame(width: 48)
            }
            VStack(alignment: .leading, spacing: 8) {
                RoundedRectangle(cornerRadius: 4)
                    .frame(maxWidth: 180, maxHeight: 14)
                RoundedRectangle(cornerRadius: 4)
                    .frame(maxWidth: 110, maxHeight: 10)
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(.quaternary)
        .padding(.vertical, 4)
        .modifier(OptionalPulse(on: pulses))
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

/// The title screen while it loads (#333): a backdrop band, the poster and
/// title lines beside it, the main button, then episode-sized rows. Close
/// enough to the real layout that nothing jumps when it lands.
struct TitleDetailSkeleton: View {
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Rectangle()
                    .aspectRatio(16 / 9, contentMode: .fit)
                HStack(alignment: .bottom, spacing: 14) {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .aspectRatio(Artwork.posterAspectRatio, contentMode: .fit)
                        .frame(width: 96)
                    VStack(alignment: .leading, spacing: 10) {
                        Block(width: 200, height: 20)
                        Block(width: 140, height: 12)
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal)
                .padding(.top, -48)
                Block(height: 50, radius: 25)
                    .padding(.horizontal)
                VStack(spacing: 12) {
                    ForEach(0..<4, id: \.self) { _ in
                        SkeletonRow(showsPoster: true, pulses: false)
                    }
                }
                .padding(.horizontal)
            }
        }
        .scrollDisabled(true)
        .ignoresSafeArea(edges: .top)
        .foregroundStyle(.quaternary)
        .skeletonPulse()
        .skeletonAccessibility()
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
                        SkeletonRow(showsPoster: true, pulses: false)
                    }
                }
            }
            .padding()
        }
        .scrollDisabled(true)
        .foregroundStyle(.quaternary)
        .skeletonPulse()
        .skeletonAccessibility()
    }
}

/// Statistics while they load (#333): the big hours figure, then tiles.
struct StatsSkeleton: View {
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .frame(height: 150)
                StatTilesSkeleton(count: 3)
                Block(height: 120, radius: 16)
                StatTilesSkeleton(count: 2)
            }
            .padding()
        }
        .scrollDisabled(true)
        .foregroundStyle(.quaternary)
        .skeletonPulse()
        .skeletonAccessibility()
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
