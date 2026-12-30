import SwiftUI
import WatchGuruAPI

/// The people behind the feed, as a row of avatars at its top.
///
/// Built from the entries already loaded, so it needs no request of its own:
/// each person once, most recent first. A ring in the accent marks someone who
/// watched something in the last day, the "who's watching now" of other
/// social apps, without claiming anyone is watching at this very moment.
struct RecentPeopleRail: View {
    let items: [FeedItemResponse]
    let openPerson: (String) -> Void

    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 52

    struct Person: Identifiable, Equatable {
        let handle: String
        let name: String
        let lastWatched: Date
        var id: String { handle }
    }

    /// Each person once, in the order the feed has them (newest first).
    nonisolated static func people(in items: [FeedItemResponse], limit: Int = 12) -> [Person] {
        var seen = Set<String>()
        var people: [Person] = []
        for item in items where seen.insert(item.handle).inserted {
            people.append(Person(handle: item.handle, name: item.name, lastWatched: item.watchedAt))
            if people.count == limit { break }
        }
        return people
    }

    var body: some View {
        let people = Self.people(in: items)
        if !people.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: 14) {
                    ForEach(people) { person in
                        let recent = person.lastWatched > .now.addingTimeInterval(-24 * 60 * 60)
                        Button { openPerson(person.handle) } label: {
                            VStack(spacing: 6) {
                                Avatar(name: person.name, handle: person.handle, size: avatarSize)
                                    .padding(3)
                                    .overlay(
                                        Circle().strokeBorder(
                                            recent ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(.quaternary),
                                            lineWidth: recent ? 2.5 : 1.5)
                                    )
                                Text(person.name)
                                    .font(.caption)
                                    .lineLimit(1)
                                    .frame(maxWidth: avatarSize + 10)
                            }
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(
                            recent
                                ? Text("\(person.name), watched in the last day")
                                : Text(verbatim: person.name))
                        .accessibilityHint(Text("Opens their profile"))
                    }
                }
                .padding(.vertical, 4)
                .padding(.horizontal, 4)
            }
        }
    }
}

/// One entry of the feed as a card: who, then the poster and what they
/// watched, then a way to keep it for later.
///
/// Artwork leads, as on the other main screens. The person is their own
/// button, the title another, and "Add to Watchlist" a third, so a tap always
/// does what it lands on.
struct FeedCard: View {
    let item: FeedItemResponse
    let want: WantState?
    /// Likes as shown, which may be ahead of the server while a tap is sent.
    let likes: Likes
    let openTitle: () -> Void
    let openPerson: () -> Void
    let wantToWatch: () -> Void
    let toggleLike: () -> Void

    struct Likes: Equatable {
        var count: Int
        var liked: Bool
    }

    enum WantState: Equatable {
        case adding
        case added
        case alreadyInLibrary
    }

    @ScaledMetric(relativeTo: .body) private var posterWidth: CGFloat = 72

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button(action: openPerson) {
                HStack(spacing: 10) {
                    Avatar(name: item.name, handle: item.handle, size: 36)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(item.name).font(.subheadline.weight(.semibold))
                        Text(verbatim: activity)
                            .font(.footnote)
                            .foregroundStyle(Color.textSecondary)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityHint(Text("Opens their profile"))

            Button(action: openTitle) {
                HStack(alignment: .top, spacing: 14) {
                    PosterView(url: item.posterUrl.flatMap(URL.init(string:)), title: item.title)
                        .frame(width: posterWidth)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        // The title is read beside it.
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(item.title)
                            .font(.headline)
                            .lineLimit(2)
                        if let shown = episode(), let heard = episode(EpisodePlace.spoken) {
                            Text(verbatim: shown)
                                .font(.subheadline)
                                .foregroundStyle(Color.textSecondary)
                                .lineLimit(2)
                                .accessibilityLabel(heard)
                        }
                        if item.rewatch {
                            Label("Rewatch", systemImage: "arrow.counterclockwise")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(Color.accentColor)
                                .padding(.top, 2)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: "chevron.forward")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(.tertiary) // a11y: glyph
                        .accessibilityHidden(true)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)

            HStack(spacing: 10) {
                likeButton
                wantButton
            }
        }
        .padding(.vertical, 6)
        // The card's actions in one long-press menu (#229).
        .contextMenu {
            Button(action: toggleLike) {
                if likes.liked {
                    Label("Unlike", systemImage: "heart.slash")
                } else {
                    Label("Like", systemImage: "heart")
                }
            }
            if want == nil {
                Button(action: wantToWatch) {
                    Label("Add to Watchlist", systemImage: "bookmark")
                }
            }
            Button(action: openPerson) {
                Label("View profile", systemImage: "person.crop.circle")
            }
        }
    }

    /// A heart and how many, as on every social feed: the lightest way to
    /// say "nice one" to somebody.
    private var likeButton: some View {
        Button(action: toggleLike) {
            HStack(spacing: 5) {
                Image(systemName: likes.liked ? "heart.fill" : "heart")
                    .foregroundStyle(likes.liked ? Color.pink : Color.textSecondary)
                    .symbolEffect(.bounce, value: likes.liked)
                if likes.count > 0 {
                    Text(verbatim: likes.count.formatted())
                        .monospacedDigit()
                        .foregroundStyle(Color.textSecondary)
                        .contentTransition(.numericText())
                }
            }
            .font(.subheadline.weight(.semibold))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
            .animation(.snappy, value: likes)
        }
        .buttonStyle(.plain)
        .sensoryFeedback(.impact(weight: .light), trigger: likes.liked) { _, now in now }
        // The label stays "Like"; selected says whether it is.
        .accessibilityLabel(Text("Like"))
        .accessibilityValue(likes.count > 0 ? Text("Likes: \(likes.count)") : Text(verbatim: ""))
        .accessibilityAddTraits(likes.liked ? .isSelected : [])
    }

    @ViewBuilder
    private var wantButton: some View {
        switch want {
        case .added:
            Label("Added to your Watchlist", systemImage: "checkmark")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.textSecondary)
                .frame(minHeight: 44)
        case .alreadyInLibrary:
            Label("Already in your library", systemImage: "checkmark")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.textSecondary)
                .frame(minHeight: 44)
        case .adding, nil:
            Button(action: wantToWatch) {
                Group {
                    if want == .adding {
                        ProgressView()
                    } else {
                        Label("Add to Watchlist", systemImage: "bookmark")
                    }
                }
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity, minHeight: 34)
            }
            .buttonStyle(.bordered)
            .disabled(want == .adding)
            .accessibilityHint(Text("Adds \(item.title) to your Watchlist"))
        }
    }

    /// "watched 2 hours ago" — the verb and the time, beside the name.
    private var activity: String {
        let when = item.watchedAt.formatted(.relative(presentation: .named))
        return String(localized: "watched · \(when)")
    }

    /// The episode's place, read short or heard in full (#381), and its name.
    private func episode(_ place: (String) -> String = EpisodePlace.short) -> String? {
        if item.episodeCount > 1 {
            return String(localized: "\(item.episodeCount) episodes")
        }
        guard item.episodeCount == 1, let code = item.episodeCode.map(place) else { return nil }
        if let name = item.episodeName { return "\(code) · \(name)" }
        return code
    }
}

/// The newest recommendation nobody has looked at yet, in the feed itself
/// rather than only behind "Recommended to you", where it waited unseen.
struct RecommendationCard: View {
    let item: RecommendationResponse
    let openTitle: () -> Void
    let seeAll: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                Avatar(name: item.name, handle: item.handle, size: 36)
                Text("\(item.name) recommends to you")
                    .font(.subheadline.weight(.semibold))
                Spacer(minLength: 0)
            }
            .accessibilityElement(children: .combine)

            Button(action: openTitle) {
                HStack(alignment: .top, spacing: 14) {
                    PosterView(url: item.posterUrl.flatMap(URL.init(string:)), title: item.title)
                        .frame(width: 56)
                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(item.title).font(.headline).lineLimit(2)
                        if let note = item.note, !note.isEmpty {
                            Text("“\(note)”")
                                .font(.subheadline)
                                .italic()
                                .foregroundStyle(Color.textSecondary)
                                .lineLimit(3)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)

            Button("See all recommendations", action: seeAll)
                .font(.subheadline.weight(.semibold))
                .buttonStyle(.borderless)
        }
        .padding(.vertical, 6)
    }
}
