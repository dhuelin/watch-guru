import SwiftUI
import WidgetKit

/// The Up Next widget, at whatever size the user gave it (#20, redesigned in #281).
///
/// One view that branches on family rather than one widget per size: the
/// content is the same three facts — series, episode, progress — and what
/// changes is how many rows fit and whether there is room for a button.
///
/// Poster-first like the app (redesign v2): the small size is the episode's
/// still with the text over it, as Apple's TV widget does; the medium and large
/// sizes put the poster beside each row. Progress is a bar, not "13 of 19".
struct UpNextWidgetView: View {

    @Environment(\.widgetFamily) private var family

    let entry: UpNextEntry

    var body: some View {
        if !entry.signedIn {
            // A prompt, not an error: nothing has gone wrong, and a red
            // exclamation mark on someone's home screen for "you are signed
            // out" is a small lie.
            WidgetMessage("Sign in to see what's next")
        } else if let feed = entry.feed, let first = feed.entries.first {
            // A tap opens the series shown (#226); the large size links each
            // row, and a tap between rows opens the first.
            Group {
                switch family {
                case .accessoryCircular: CircularGauge(episode: first)
                case .accessoryRectangular: LockScreen(episode: first)
                case .accessoryInline: Text(verbatim: "\(first.title) · \(EpisodePlace.short(first.episodeCode))")
                case .systemLarge, .systemExtraLarge: Stack(feed: feed)
                case .systemMedium: Medium(episode: first, feed: feed)
                default: Small(episode: first, feed: feed)
                }
            }
            .widgetURL(first.link)
        } else if entry.feed == nil {
            // No feed at all: the app has never fetched Up Next on this device.
            WidgetMessage("Open Watch Guru to get started")
        } else {
            WidgetMessage("Nothing waiting")
        }
    }
}

/// The background the small size draws: the next episode's still, darkened
/// at the bottom so the text over it reads. Applied by the widget
/// configuration, because only `containerBackground` reaches the edges and is
/// removed correctly in StandBy and on a tinted home screen.
struct UpNextBackground: View {

    @Environment(\.widgetFamily) private var family

    let entry: UpNextEntry

    var body: some View {
        if family == .systemSmall, entry.signedIn,
           let image = WidgetArtworkImage.load(entry.first?.backdrop) {
            WidgetArtworkImage.picture(image)
                .overlay {
                    // Never under 55%, so white text clears 4.5:1 on any
                    // still, wherever a long title or large text starts.
                    LinearGradient(
                        stops: [
                            .init(color: .black.opacity(0.6), location: 0),
                            .init(color: .black.opacity(0.55), location: 0.2),
                            .init(color: .black.opacity(0.55), location: 0.35),
                            .init(color: .black.opacity(0.65), location: 0.45),
                            .init(color: .black.opacity(0.85), location: 1),
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                }
                .accessibilityHidden(true)
        } else {
            Rectangle().fill(.fill.tertiary)
        }
    }
}

/// Small: the still behind, and series, episode and progress over it.
private struct Small: View {

    @Environment(\.widgetRenderingMode) private var renderingMode

    let episode: WidgetFeed.Episode
    let feed: WidgetFeed

    /// White on the photo; the system's own colours when there is no photo or
    /// the home screen is tinted and the photo is gone.
    private var overImage: Bool {
        renderingMode == .fullColor && WidgetArtworkImage.exists(episode.backdrop)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            WidgetHeading("Up Next", onImage: overImage)
            Spacer(minLength: 0)
            Text(episode.title)
                .font(.headline)
                .lineLimit(2)
            Text(episode.subtitle)
                .accessibilityLabel(episode.spokenSubtitle)
                .font(.caption)
                .opacity(0.85)
                .lineLimit(1)
            WidgetProgressBar(progress: episode.progress)
                .padding(.top, 4)
            StaleNote(storedAt: feed.storedAt)
        }
        .foregroundStyle(overImage ? AnyShapeStyle(.white) : AnyShapeStyle(.primary))
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityValue(Text("\(episode.watchedEpisodes) of \(episode.airedEpisodes) episodes watched"))
    }
}

/// Medium: the poster, the episode, progress and the Watched button.
private struct Medium: View {

    let episode: WidgetFeed.Episode
    let feed: WidgetFeed

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            WidgetArtworkImage(name: episode.poster)
                .aspectRatio(2.0 / 3.0, contentMode: .fit)
                .clipShape(.rect(cornerRadius: 10))
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 2) {
                WidgetHeading("Up Next")
                Text(episode.title)
                    .font(.headline)
                    .lineLimit(2)
                    .padding(.top, 2)
                Text(episode.subtitle)
                    .accessibilityLabel(episode.spokenSubtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                Spacer(minLength: 4)
                WidgetProgressBar(progress: episode.progress)
                HStack {
                    Text("\(episode.watchedEpisodes) of \(episode.airedEpisodes) episodes watched")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                    Spacer(minLength: 4)
                    MarkButton(episode: episode)
                }
                StaleNote(storedAt: feed.storedAt)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// Large: several series, each with its poster, progress and a check button.
private struct Stack: View {

    let feed: WidgetFeed

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            WidgetHeading("Up Next")

            // Four is what fits; a fifth row would be drawn clipped, which looks
            // like a rendering fault rather than a list that continues.
            ForEach(feed.entries.prefix(4)) { episode in
                HStack(alignment: .center, spacing: 10) {
                    Link(destination: episode.link) {
                        HStack(spacing: 10) {
                            PosterThumbnail(name: episode.poster, width: 34)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(episode.title)
                                    .font(.subheadline.weight(.semibold))
                                    .lineLimit(1)
                                Text(episode.subtitle)
                                    .accessibilityLabel(episode.spokenSubtitle)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                WidgetProgressBar(progress: episode.progress)
                                    .padding(.top, 2)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .accessibilityElement(children: .combine)
                    }
                    .foregroundStyle(.primary)
                    MarkButton(episode: episode, compact: true)
                }
            }

            Spacer(minLength: 0)
            StaleNote(storedAt: feed.storedAt)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        // Four rows fit the text sizes most people use; past that the last
        // would be cut.
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
    }
}

/// Lock screen and StandBy: series, episode and a progress gauge, tinted by
/// the system.
///
/// No button. An accessory widget sits where a glance is all anyone gives it;
/// a tap target there competes with unlocking the phone.
private struct LockScreen: View {

    let episode: WidgetFeed.Episode

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(episode.title)
                .font(.headline)
                .lineLimit(1)
                .widgetAccentable()
            Text(episode.subtitle)
                .accessibilityLabel(episode.spokenSubtitle)
                .font(.caption)
                .lineLimit(1)
            Gauge(value: episode.progress) { EmptyView() }
                .gaugeStyle(.accessoryLinearCapacity)
                .accessibilityHidden(true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

/// The round lock-screen size: how far into the series, with the episode code
/// in the middle.
private struct CircularGauge: View {

    let episode: WidgetFeed.Episode

    var body: some View {
        Gauge(value: episode.progress) {
            EmptyView()
        } currentValueLabel: {
            Text(verbatim: EpisodePlace.short(episode.episodeCode))
                .font(.caption2.weight(.semibold))
                .minimumScaleFactor(0.6)
        }
        .gaugeStyle(.accessoryCircularCapacity)
        .widgetAccentable()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: "\(episode.title), \(EpisodePlace.spoken(episode.episodeCode))"))
        .accessibilityValue(Text("\(episode.watchedEpisodes) of \(episode.airedEpisodes) episodes watched"))
    }
}

/// The one interactive control.
///
/// `Button(intent:)` rather than a link: the intent runs in the widget's process
/// and the app never appears. That is the difference between this widget and a
/// shortcut to the app.
private struct MarkButton: View {

    let episode: WidgetFeed.Episode
    var compact = false

    var body: some View {
        Button(intent: MarkWatchedIntent(episodeId: episode.episodeId, titleId: episode.titleId)) {
            if compact {
                Image(systemName: "checkmark")
                    .font(.footnote.weight(.semibold))
                    .frame(width: 18, height: 18)
            } else {
                Label("Watched", systemImage: "checkmark")
                    .font(.caption.weight(.semibold))
            }
        }
        .buttonStyle(.borderedProminent)
        .buttonBorderShape(compact ? .circle : .capsule)
        .foregroundStyle(Color.widgetOnAccent)
        .accessibilityLabel(Text("Mark \(EpisodePlace.spoken(episode.episodeCode)) of \(episode.title) watched"))
    }
}

/// Says so when the feed is old.
///
/// A home screen offers no other clue. Silent below a day, because "as of four
/// minutes ago" is noise on a widget that is almost always current.
private struct StaleNote: View {

    let storedAt: Date

    var body: some View {
        if Date.now.timeIntervalSince(storedAt) > 24 * 60 * 60 {
            Text("As of \(storedAt.formatted(date: .abbreviated, time: .omitted))")
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
    }
}

extension WidgetFeed.Episode {

    /// What the small size puts behind its text: the still, or the poster
    /// when there is none, as after a mark from the widget moves a row up
    /// whose still was never fetched.
    var backdrop: String? {
        WidgetArtworkImage.exists(still) ? still : poster
    }

    /// Opens this series in the app (DeepLinks in the app target).
    var link: URL {
        URL(string: "watchguru://titles/\(titleId)/episodes/\(episodeId)")!
    }
}
