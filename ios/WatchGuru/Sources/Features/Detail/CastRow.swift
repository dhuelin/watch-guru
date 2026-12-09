import SwiftUI
import WatchGuruAPI

/// The main cast as a row of round headshots, name and role, that scrolls
/// sideways like the poster rails. Information only: there is no person
/// screen to open yet.
struct CastRow: View {
    let cast: [CastMemberResponse]

    @ScaledMetric(relativeTo: .caption) private var scaledPhoto: CGFloat = 72

    /// Grows with the text, but no further than Android's 1.5x: at the
    /// largest accessibility sizes a 240pt face would push the names off.
    private var photo: CGFloat { min(scaledPhoto, 108) }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Cast").font(.title3.bold())
                .accessibilityAddTraits(.isHeader)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    // By position: ids repeat if a person is listed twice.
                    ForEach(Array(cast.enumerated()), id: \.offset) { item in
                        person(item.element)
                    }
                }
                .padding(.horizontal, 16)
            }
            // The row runs to the screen's edges while the heading keeps
            // the list's margin.
            .padding(.horizontal, -16)
        }
    }

    private func person(_ member: CastMemberResponse) -> some View {
        VStack(spacing: 6) {
            Circle()
                .fill(.quaternary)
                .frame(width: photo, height: photo)
                .overlay {
                    if let url = member.profileUrl.flatMap(URL.init(string:)) {
                        AsyncImage(url: url) { image in
                            image.resizable().scaledToFill()
                        } placeholder: {
                            initials(member.name)
                        }
                    } else {
                        initials(member.name)
                    }
                }
                .clipShape(Circle())
            Text(member.name)
                .font(.caption.weight(.semibold))
                .lineLimit(2)
                .multilineTextAlignment(.center)
            if let character = member.character {
                Text(character)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
            }
        }
        .frame(width: photo + 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(member.character.map { String(localized: "\(member.name) as \($0)") } ?? member.name))
    }

    private func initials(_ name: String) -> some View {
        Text(PosterView.initials(of: name))
            .font(.headline)
            .foregroundStyle(.secondary)
    }
}
