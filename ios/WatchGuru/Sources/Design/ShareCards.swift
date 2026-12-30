import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Which card was shared, for the `share_card` event (#257). Never which
/// title or whose profile.
enum ShareCardKind: String, CaseIterable {
    case stats
    case favourites
    case log
    case monthlyWrap = "monthly_wrap"

    /// Where to get the app, as drawn on every card and short enough to type:
    /// the website sends each phone to its store (website/src/get.js).
    static let appAddress = "watchguru.moonwiselabs.com/get" // not copy

    /// The same as a link after the card's text (#301), with the source the
    /// website counts it under (#428).
    var appLink: String {
        let source = switch self {
        case .stats: "card_stats" // not copy
        case .favourites: "card_favourites" // not copy
        case .log: "card_log" // not copy
        case .monthlyWrap: "card_wrap" // not copy
        }
        return "https://\(Self.appAddress)?src=\(source)"
    }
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
            // The address beside the logo: stories and saved images take the
            // picture without its text (#429).
            HStack(spacing: 12) {
                Image("WatchGuruLogo")
                    .resizable()
                    .scaledToFit()
                    .frame(height: 40)
                Text(verbatim: ShareCardKind.appAddress)
                    .font(.system(size: 14))
                    .foregroundStyle(Color.textSecondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
            }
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
                        .foregroundStyle(Color.textSecondary)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

enum ShareCardRenderer {
    /// A card as PNG data, or nil if rendering failed.
    @MainActor
    static func png(of card: some View) -> Data? {
        let renderer = ImageRenderer(content: card)
        renderer.scale = 3
        renderer.isOpaque = true
        return renderer.uiImage?.pngData()
    }

    /// A poster for a card. Nil on any failure: the card then shows the
    /// title's initials rather than not being shareable at all.
    static func poster(_ urlString: String?) async -> UIImage? {
        guard let urlString, let url = URL(string: sized(urlString)) else { return nil }
        // Short: the share target waits for this, and initials beat a hang.
        let request = URLRequest(url: url, timeoutInterval: 5)
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200
        else { return nil }
        return UIImage(data: data)
    }

    /// TMDB posters at w500: sharp for a 170 pt poster at 3x, and a fraction
    /// of the original's download.
    static func sized(_ url: String) -> String {
        guard let range = url.range(of: #"image\.tmdb\.org/t/p/[^/]+/"#, options: .regularExpression) else { return url }
        return url.replacingCharacters(in: range, with: "image.tmdb.org/t/p/w500/")
    }
}

/// A card as the share sheet sees it: drawn only once the person picks where
/// it goes, so nothing renders while they rate or scroll, and the button can
/// show at once.
struct ShareCardFile: Transferable, Sendable {
    let kind: ShareCardKind
    let make: @Sendable () async -> Data?

    struct RenderFailed: Error {}

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .png) { card in
            guard let data = await card.make() else { throw RenderFailed() }
            // Counted here, not on the tap: a real share, however it was
            // started (VoiceOver, keyboard), and not a cancelled sheet.
            UsageAnalytics.log(.shareCard(card.kind))
            return data
        }
    }
}

/// The share button for a card: the system share sheet with the image and a
/// line of text, ending with where to get the app (#301).
struct ShareCardLink<Label: View>: View {
    let kind: ShareCardKind
    let message: String
    let make: @Sendable () async -> Data?
    @ViewBuilder let label: () -> Label

    var body: some View {
        ShareLink(
            item: ShareCardFile(kind: kind, make: make),
            message: Text(verbatim: "\(message) \(kind.appLink)"),
            preview: SharePreview(Text(verbatim: message), image: Image("WatchGuruLogo")),
            label: label
        )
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
                    .foregroundStyle(value > 0 ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(.tertiary)) // a11y: glyph
            }
        }
        .font(.system(size: 28))
    }
}
