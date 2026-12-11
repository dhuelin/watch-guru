import SwiftUI
import UIKit

/// Which card was shared, for the `share_card` event (#257). Never which
/// title or whose profile.
enum ShareCardKind: String {
    case stats
    case favourites
    case log
}

/// A story-sized image to share (#257): 360 x 640 points, rendered at 3x to
/// 1080 x 1920, the size Instagram and TikTok stories expect.
///
/// Always dark, whatever the phone is set to, so a shared card looks the
/// same for everybody who sees it, and the logo sits on the background it
/// was drawn for. Text sizes are fixed for the same reason.
struct ShareCardCanvas<Content: View>: View {
    static var size: CGSize { CGSize(width: 360, height: 640) }

    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            content()
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            Image("WatchGuruLogo")
                .resizable()
                .scaledToFit()
                .frame(height: 40)
        }
        .padding(28)
        .frame(width: Self.size.width, height: Self.size.height)
        .background {
            LinearGradient(
                colors: [Color.accentColor.opacity(0.38), Color.screenBackground],
                startPoint: .top,
                endPoint: .center
            )
            .background(Color.screenBackground)
        }
        .environment(\.colorScheme, .dark)
        .environment(\.dynamicTypeSize, .large)
    }
}

/// A poster on a card: the downloaded image, or the title's initials when
/// there is none. ImageRenderer draws in one pass and cannot wait for an
/// AsyncImage, so posters are fetched before rendering.
struct ShareCardPoster: View {
    let image: UIImage?
    let title: String
    var cornerRadius: CGFloat = 10

    var body: some View {
        Color.cardBackground
            .aspectRatio(2.0 / 3.0, contentMode: .fit)
            .overlay {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFill()
                } else {
                    Text(verbatim: PosterView.initials(of: title))
                        .font(.system(size: 26, weight: .bold))
                        .foregroundStyle(.secondary)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

enum ShareCardRenderer {
    /// The card as a shareable image, or nil if rendering failed.
    @MainActor
    static func image(of card: some View) -> Image? {
        let renderer = ImageRenderer(content: card)
        renderer.scale = 3
        renderer.isOpaque = true
        return renderer.uiImage.map { Image(uiImage: $0) }
    }

    /// A poster for a card. Nil on any failure: the card then shows the
    /// title's initials rather than not being shareable at all.
    static func poster(_ urlString: String?) async -> UIImage? {
        guard let urlString, let url = URL(string: urlString) else { return nil }
        guard let (data, response) = try? await URLSession.shared.data(from: url),
              (response as? HTTPURLResponse)?.statusCode == 200
        else { return nil }
        return UIImage(data: data)
    }
}

/// The share button for a card: the system share sheet with the image and a
/// line of text, and the `share_card` event when it is tapped.
struct ShareCardLink<Label: View>: View {
    let kind: ShareCardKind
    let image: Image
    let message: String
    @ViewBuilder let label: () -> Label

    var body: some View {
        ShareLink(
            item: image,
            message: Text(verbatim: message),
            preview: SharePreview(Text(verbatim: message), image: image),
            label: label
        )
        .simultaneousGesture(TapGesture().onEnded { UsageAnalytics.sharedCard(kind) })
    }
}

/// Five stars for a rating out of ten, an odd number being half a star; the
/// same reading as the log sheet's rating.
struct ShareCardStars: View {
    let rating: Int

    var body: some View {
        HStack(spacing: 4) {
            ForEach(1...5, id: \.self) { star in
                let value = rating - (star - 1) * 2
                Image(systemName: value >= 2 ? "star.fill" : value == 1 ? "star.leadinghalf.filled" : "star")
                    .foregroundStyle(value > 0 ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(.tertiary))
            }
        }
        .font(.system(size: 28))
    }
}
