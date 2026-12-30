import SwiftUI
import WidgetKit

/// The Coming up widget (#281): new episodes of the series in the library,
/// by day, from the feed the app writes (``ComingUpFeed``).
///
/// One timeline entry per midnight for a week. The feed holds two weeks of
/// days; each entry shows what is left of it from that day on, so yesterday's
/// episode drops off and "Tomorrow" turns into "Today" with the app closed.
struct ComingUpProvider: TimelineProvider {

    func placeholder(in context: Context) -> ComingUpTimelineEntry {
        ComingUpTimelineEntry(date: .now, feed: .placeholder, signedIn: true)
    }

    func getSnapshot(in context: Context, completion: @escaping (ComingUpTimelineEntry) -> Void) {
        let stored = ComingUpFeedStore().read()
        // The gallery shows something for a new user too.
        let feed: ComingUpFeed? = context.isPreview && stored == nil ? ComingUpFeed.placeholder : stored
        completion(
            ComingUpTimelineEntry(
                date: .now,
                feed: feed,
                signedIn: context.isPreview || KeychainTokenStore().tokens() != nil
            )
        )
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<ComingUpTimelineEntry>) -> Void) {
        let feed = ComingUpFeedStore().read()
        let signedIn = KeychainTokenStore().tokens() != nil
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        let midnights = (1...7).compactMap { calendar.date(byAdding: .day, value: $0, to: today) }
        let entries = [ComingUpTimelineEntry(date: .now, feed: feed, signedIn: signedIn)]
            + midnights.map { ComingUpTimelineEntry(date: $0, feed: feed, signedIn: signedIn) }
        completion(Timeline(entries: entries, policy: .atEnd))
    }
}

struct ComingUpTimelineEntry: TimelineEntry {
    let date: Date
    let feed: ComingUpFeed?
    let signedIn: Bool

    /// What has not aired yet, as of this entry's day.
    var releases: [ComingUpFeed.Release] { feed?.upcoming(from: date) ?? [] }

    /// The feed is from more than a week before this entry: it covers two
    /// weeks, so by now series may have new episodes it does not know about.
    var stale: Bool {
        guard let feed else { return false }
        return date.timeIntervalSince(feed.storedAt) > 7 * 24 * 60 * 60
    }
}

extension ComingUpFeed {
    /// For the placeholder and the gallery. Never shown as real data.
    static var placeholder: ComingUpFeed {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        func day(_ offset: Int) -> String {
            dayString(calendar.date(byAdding: .day, value: offset, to: today) ?? today, calendar: calendar)
        }
        return ComingUpFeed(
            releases: [
                Release(titleId: 1, title: "Severance", episodeLine: "S02E05 · Trojan's Horse", // not copy
                        day: day(0), serviceName: "Apple TV+", badge: nil, artwork: nil), // not copy
                Release(titleId: 2, title: "The Bear", episodeLine: "S04E01 · Groundhog", // not copy
                        day: day(1), serviceName: "Disney+", badge: nil, artwork: nil), // not copy
                Release(titleId: 3, title: "Slow Horses", episodeLine: "S05E03 · Hard Lessons", // not copy
                        day: day(3), serviceName: "Apple TV+", badge: nil, artwork: nil), // not copy
                Release(titleId: 4, title: "Andor", episodeLine: "S02E01 · One Year Later", // not copy
                        day: day(5), serviceName: "Disney+", badge: nil, artwork: nil), // not copy
            ],
            storedAt: .now
        )
    }
}

struct ComingUpWidget: Widget {

    private let kind = "ComingUpWidget"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: ComingUpProvider()) { entry in
            ComingUpWidgetView(entry: entry)
                .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName("Coming Up")
        .description("New episodes of the series you follow, by day.")
        .supportedFamilies([
            .systemSmall,
            .systemMedium,
            .systemLarge,
            .systemExtraLarge,
            .accessoryCircular,
            .accessoryRectangular,
            .accessoryInline,
        ])
    }
}

struct ComingUpWidgetView: View {

    @Environment(\.widgetFamily) private var family

    let entry: ComingUpTimelineEntry

    var body: some View {
        if !entry.signedIn {
            WidgetMessage("Sign in to see what's next")
        } else if entry.feed == nil || (entry.stale && entry.releases.isEmpty) {
            // Never fetched, or fetched so long ago that "nothing coming up"
            // could be untrue: the app knows, the widget does not.
            WidgetMessage(entry.feed == nil ? "Open Watch Guru to get started" : "Open Watch Guru to update")
                .widgetURL(ComingUpFeed.calendarLink)
        } else if let first = entry.releases.first {
            switch family {
            case .accessoryCircular:
                CalendarDay(release: first).widgetURL(first.link)
            case .accessoryRectangular:
                LockScreenRelease(release: first, now: entry.date).widgetURL(first.link)
            case .accessoryInline:
                Text(verbatim: "\(DayLabel.string(for: first, now: entry.date)) · \(first.title)")
                    .widgetURL(first.link)
            case .systemSmall:
                NextRelease(release: first, now: entry.date).widgetURL(first.link)
            // Rows counted to fit: a clipped last row reads as a rendering
            // fault, not as a list that continues. Medium: heading and two
            // rows of a 26 pt poster (39 pt); large: five of 30 pt (45 pt).
            case .systemMedium:
                ReleaseList(entry: entry, rows: 2, posterWidth: 26)
                    .widgetURL(ComingUpFeed.calendarLink)
            default:
                ReleaseList(entry: entry, rows: 5, posterWidth: 30)
                    .widgetURL(ComingUpFeed.calendarLink)
            }
        } else {
            WidgetMessage("Nothing coming up")
                .widgetURL(ComingUpFeed.calendarLink)
        }
    }
}

/// "Today", "Tomorrow", a weekday within the week, a date beyond it.
///
/// A `String` rather than a `Text`, so the one-line lock-screen size can put
/// it in front of the series name in a single `Text`.
enum DayLabel {

    static func string(for release: ComingUpFeed.Release, now: Date, calendar: Calendar = .current) -> String {
        guard let day = ComingUpFeed.date(of: release.day, calendar: calendar) else { return release.day }
        let today = calendar.startOfDay(for: now)
        let days = calendar.dateComponents([.day], from: today, to: day).day ?? 0
        switch days {
        case ...0: return String(localized: "Today")
        case 1: return String(localized: "Tomorrow")
        case 2...6: return day.formatted(.dateTime.weekday(.wide))
        default: return day.formatted(.dateTime.day().month(.abbreviated))
        }
    }

    static func text(for release: ComingUpFeed.Release, now: Date) -> Text {
        Text(verbatim: string(for: release, now: now))
    }
}

/// Small: the next release, its day large, as Calendar's Up Next widget does.
private struct NextRelease: View {

    let release: ComingUpFeed.Release
    let now: Date

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .top) {
                WidgetHeading("Coming Up")
                Spacer(minLength: 4)
                PosterThumbnail(name: release.artwork, width: 30)
            }
            Spacer(minLength: 0)
            DayLabel.text(for: release, now: now)
                .font(.title3.weight(.bold))
                .foregroundStyle(.tint)
                .widgetAccentable()
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Text(release.title)
                .font(.headline)
                .lineLimit(2)
            Text(verbatim: release.episodeLine)
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            if let detail = release.detail {
                Text(verbatim: detail)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

/// Medium and large: the next releases, the day named once beside the first
/// release of it, like the list view of the app's calendar.
private struct ReleaseList: View {

    let entry: ComingUpTimelineEntry
    let rows: Int
    let posterWidth: CGFloat

    private var now: Date { entry.date }

    var body: some View {
        let shown = Array(entry.releases.prefix(rows))
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Link(destination: ComingUpFeed.calendarLink) {
                    WidgetHeading("Coming Up")
                }
                Spacer(minLength: 4)
                // On the heading's line, not a row of its own, which would
                // push the last release out of a medium widget.
                if entry.stale, let feed = entry.feed {
                    Text("As of \(feed.storedAt.formatted(date: .abbreviated, time: .omitted))")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            ForEach(Array(shown.enumerated()), id: \.element.id) { index, release in
                Link(destination: release.link) {
                    HStack(spacing: 10) {
                        Group {
                            if index == 0 || shown[index - 1].day != release.day {
                                DayLabel.text(for: release, now: now)
                                    .foregroundStyle(.tint)
                                    .widgetAccentable()
                            } else {
                                Text(verbatim: "")
                            }
                        }
                        .font(.caption.weight(.semibold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                        .frame(width: 64, alignment: .leading)

                        PosterThumbnail(name: release.artwork, width: posterWidth)

                        VStack(alignment: .leading, spacing: 1) {
                            Text(release.title)
                                .font(.subheadline.weight(.semibold))
                                .lineLimit(1)
                            Text(verbatim: release.episodeLine)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .accessibilityElement(children: .combine)
                }
                .foregroundStyle(.primary)
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        // Rows are counted for the sizes text usually has; past that the
        // last one would be cut, as in Apple's own list widgets.
        .dynamicTypeSize(...DynamicTypeSize.xLarge)
    }
}

/// Lock screen: the day, the series and the episode.
private struct LockScreenRelease: View {

    let release: ComingUpFeed.Release
    let now: Date

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            DayLabel.text(for: release, now: now)
                .font(.headline)
                .widgetAccentable()
                .lineLimit(1)
            Text(release.title)
                .font(.caption.weight(.semibold))
                .lineLimit(1)
            Text(verbatim: release.episodeLine)
                .font(.caption)
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

/// The round size: the day of the next release, as a calendar leaf.
private struct CalendarDay: View {

    let release: ComingUpFeed.Release

    var body: some View {
        let day = ComingUpFeed.date(of: release.day) ?? .now
        ZStack {
            AccessoryWidgetBackground()
            VStack(spacing: -2) {
                Text(day, format: .dateTime.weekday(.abbreviated))
                    .font(.caption2.weight(.semibold))
                    .textCase(.uppercase)
                    .widgetAccentable()
                Text(day, format: .dateTime.day())
                    .font(.title2.weight(.bold))
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: release.title))
        .accessibilityValue(Text(day, format: .dateTime.weekday(.wide).day().month(.wide)))
    }
}

extension ComingUpFeed {
    /// Opens Coming up on Home (DeepLinks in the app target).
    static let calendarLink = URL(string: "watchguru://coming-up")!
}

extension ComingUpFeed.Release {

    /// Opens this series in the app.
    var link: URL { URL(string: "watchguru://titles/\(titleId)")! }

    /// "Season finale · Netflix", whichever of the two are known.
    var detail: String? {
        let parts = [badge, serviceName].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}
