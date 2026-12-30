import SwiftUI

/// The building blocks of the poster-first screens: artwork leads, text
/// follows. Up Next, Library, Search and Profile are built from these, so a
/// card, a chip or a progress strip looks the same wherever it appears.

/// A screen section's title: bigger and bolder than a list's grouped header,
/// because on these screens a section is a shelf, not a group of settings.
struct ShelfTitle: View {
    let title: LocalizedStringKey

    init(_ title: LocalizedStringKey) {
        self.title = title
    }

    var body: some View {
        Text(title)
            .font(.title3.bold())
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }
}

/// A thin progress bar laid along the bottom edge of artwork, the way a
/// streaming app shows how far into something you are.
///
/// Decoration: whoever shows it also says the same in words, which is what
/// VoiceOver reads.
struct ProgressStrip: View {
    let fraction: Double
    var height: CGFloat = 4

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Rectangle().fill(.black.opacity(0.45))
                Rectangle()
                    .fill(Color.accentColor)
                    .frame(width: proxy.size.width * min(max(fraction, 0), 1))
            }
        }
        .frame(height: height)
        .accessibilityHidden(true)
    }
}

/// An episode still at 16:9, the hero artwork on Up Next.
///
/// TMDB has no still for many episodes, especially new ones, so the poster
/// stands in, cropped to fill; with neither, a tinted surface with the
/// title's initials, as `PosterView` does.
struct StillView: View {
    let url: URL?
    let fallbackURL: URL?
    let title: String

    var body: some View {
        Rectangle()
            .fill(Color.accentColor.opacity(0.25))
            .aspectRatio(Artwork.backdropAspectRatio, contentMode: .fit)
            .overlay {
                if let url {
                    RemoteImage(url: url) { Color.clear } fallback: { poster }
                } else {
                    poster
                }
            }
            .clipped()
            .accessibilityHidden(true)
    }

    @ViewBuilder
    private var poster: some View {
        if let fallbackURL {
            RemoteImage(url: fallbackURL) { Color.clear } fallback: { initials }
        } else {
            initials
        }
    }

    private var initials: some View {
        Text(PosterView.initials(of: title))
            .font(.largeTitle.bold())
            .foregroundStyle(Color.textSecondary)
    }
}

/// One filter in a horizontal row of choices: filled when chosen, outlined
/// when not. A real button with the selected trait, so VoiceOver says which
/// filter is on.
struct FilterChip: View {
    /// A `Text`, so a caller can pass a key or a label it has already
    /// looked up.
    let title: Text
    let isSelected: Bool
    /// A small symbol in front of the title, such as the tick on a season
    /// already watched; nil for none.
    var systemImage: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                if let systemImage {
                    Image(systemName: systemImage)
                        .font(.caption.weight(.bold))
                        .foregroundStyle(isSelected ? Color.onAccent : Color.accentColor)
                        .accessibilityHidden(true)
                }
                title
            }
            .font(.subheadline.weight(.semibold))
            .padding(.horizontal, 14)
            .frame(minHeight: 36)
            .foregroundStyle(isSelected ? Color.onAccent : Color.primary)
            .background {
                Capsule().fill(isSelected ? Color.accentColor : Color.cardBackground)
            }
            .overlay {
                Capsule().strokeBorder(isSelected ? Color.clear : Color.controlOutline)
            }
            // A 36 pt capsule, a 44 pt target (HIG minimum, #230): the
            // padding outside the background is invisible and still tappable.
            .padding(.vertical, 4)
            .contentShape(Rectangle())
            // The pointer's highlight keeps the capsule's shape.
            .contentShape(.hoverEffect, Capsule())
            .hoverEffect(.highlight)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

/// A settings row's label with a coloured icon tile in front, as in the
/// system's own Settings app: the tile's colour lets the eye find a row
/// before reading it.
struct SettingsLabel: View {
    let title: LocalizedStringKey
    let detail: LocalizedStringKey?
    let systemImage: String
    let tint: Color
    /// Grows with the text beside it, as the system's own tiles do.
    @ScaledMetric(relativeTo: .body) private var tile: CGFloat = 28

    init(_ title: LocalizedStringKey, detail: LocalizedStringKey? = nil, systemImage: String, tint: Color) {
        self.title = title
        self.detail = detail
        self.systemImage = systemImage
        self.tint = tint
    }

    var body: some View {
        Label {
            if let detail {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                    Text(detail)
                        .font(.subheadline)
                        .foregroundStyle(Color.textSecondary)
                }
            } else {
                Text(title)
            }
        } icon: {
            Image(systemName: systemImage)
                .font(.system(size: tile * 0.5, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: tile, height: tile)
                .background(tint, in: RoundedRectangle(cornerRadius: tile / 4, style: .continuous))
        }
    }
}

/// The round "mark watched" control: filled on artwork, where it has to
/// stand out from a busy still, outlined in a list, where a column of filled
/// circles would shout.
struct CheckCircleButton: View {
    enum Style { case filled, outlined }

    let style: Style
    /// Marked, and the next episode is not here yet. It shows with the tap
    /// (#414), where a spinner used to say only that something was going on.
    let done: Bool
    let accessibilityLabel: Text
    let action: () -> Void

    /// Bumped when it turns done, and not when the next episode arrives.
    @State private var bounces = 0

    /// Filled while it waits to be tapped, or while it is done: whichever of
    /// the two the style does not start with.
    private var solid: Bool { (style == .filled) != done }

    var body: some View {
        // Not disabled while done, which would fade the very tick the tap
        // asked for; the tap is ignored instead.
        Button { if !done { action() } } label: {
            // A fixed size: the circle is fixed too, and a glyph
            // that grew with Dynamic Type would spill out of it.
            Image(systemName: "checkmark")
                .font(.system(size: 17, weight: .bold))
                .symbolEffect(.bounce, value: bounces)
                .frame(width: 44, height: 44)
                .foregroundStyle(solid ? Color.onAccent : Color.accentColor)
                .background {
                    if solid {
                        Circle().fill(Color.accentColor)
                    } else if style == .filled {
                        // Still on artwork, so still a full circle.
                        Circle().fill(Color.onAccent)
                    } else {
                        Circle().strokeBorder(Color.accentColor.opacity(0.45), lineWidth: 1.5)
                    }
                }
                .contentShape(Circle())
                .contentShape(.hoverEffect, Circle())
                .hoverEffect(.highlight)
        }
        .buttonStyle(.plain)
        .onChange(of: done) { _, now in if now { bounces += 1 } }
        // With the tap, not with the server's answer.
        .sensoryFeedback(.success, trigger: done) { _, now in now }
        .accessibilityLabel(accessibilityLabel)
        .accessibilityValue(done ? Text("Watched") : Text(verbatim: ""))
        // SwiftUI reads the checkmark symbol as "selected", ticked or not (#562).
        .accessibilityRemoveTraits(.isSelected)
    }
}
