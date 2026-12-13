import SwiftUI
import UIKit
import WidgetKit

/// What both widgets draw with (#281): artwork from the App Group, the
/// progress bar, the empty states.

/// A poster or still the app stored for the widgets, or a quiet placeholder.
///
/// Read from disk on every draw. The files are a few kilobytes each and a
/// widget draws a handful, so there is nothing worth caching, and a cache in
/// a process that the system kills at will would be empty anyway.
struct WidgetArtworkImage: View {

    let name: String?

    var body: some View {
        if let image = Self.load(name) {
            Self.picture(image)
                .resizable()
                .scaledToFill()
        } else {
            Rectangle()
                .fill(.fill.tertiary)
                .overlay {
                    Image(systemName: "tv")
                        .font(.caption)
                        .foregroundStyle(.tertiary)
                }
                .accessibilityHidden(true)
        }
    }

    static func load(_ name: String?) -> UIImage? {
        guard let name else { return nil }
        return UIImage(contentsOfFile: WidgetArtwork().url(of: name).path())
    }

    /// Desaturated and tinted with the rest when the home screen is tinted
    /// (iOS 18), as Apple's TV and Music widgets do, rather than a full-colour
    /// photo in a monochrome screen.
    static func picture(_ image: UIImage) -> Image {
        if #available(iOS 18.0, *) {
            Image(uiImage: image).widgetAccentedRenderingMode(.accentedDesaturated)
        } else {
            Image(uiImage: image)
        }
    }
}

/// A poster at a fixed width, 2:3, with the corner radius Apple's own
/// widgets give small artwork.
struct PosterThumbnail: View {

    let name: String?
    let width: CGFloat

    var body: some View {
        WidgetArtworkImage(name: name)
            .frame(width: width, height: width * 1.5)
            .clipShape(.rect(cornerRadius: width > 40 ? 8 : 5))
            .accessibilityHidden(true)
    }
}

/// Watched share of a series, as the app's own cards show it.
struct WidgetProgressBar: View {

    let progress: Double

    var body: some View {
        ProgressView(value: progress)
            .progressViewStyle(.linear)
            .tint(.accentColor)
            .accessibilityHidden(true)
    }
}

/// A section's name at the top of a widget, in the accent colour, as in
/// Apple's Calendar and Reminders widgets.
struct WidgetHeading: View {

    let text: LocalizedStringKey

    init(_ text: LocalizedStringKey) { self.text = text }

    var body: some View {
        Text(text)
            .font(.caption.weight(.semibold))
            .foregroundStyle(.tint)
            .textCase(.uppercase)
            .widgetAccentable()
            .lineLimit(1)
    }
}

/// Every state that is not a list.
struct WidgetMessage: View {

    @Environment(\.widgetFamily) private var family

    private let text: LocalizedStringKey

    init(_ text: LocalizedStringKey) { self.text = text }

    var body: some View {
        Text(text)
            .font(family == .accessoryRectangular ? .caption : .footnote)
            .multilineTextAlignment(.center)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
