import SwiftUI
import WatchGuruAPI

/// Four figures under the profile header: what has been watched, and the
/// streak, so the profile says something about the person before the
/// settings start. The whole strip opens the statistics.
struct ProfileStatsStrip: View {
    let stats: WatchStats

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { tiles }
            Grid(horizontalSpacing: 8, verticalSpacing: 8) {
                GridRow { tile(episodesValue, "Episodes"); tile(filmsValue, "Films") }
                GridRow { tile(Text("\(hours.formatted()) h"), "Past 12 months"); streakTile }
            }
            // One a row at the largest text sizes, where even two clip.
            VStack(spacing: 8) { tiles }
        }
        .accessibilityElement(children: .combine)
    }

    /// Hours over the last twelve months rather than the calendar year: in
    /// January a calendar year would read as almost nothing.
    private var hours: Int { Int((Double(stats.minutesLast365Days) / 60).rounded()) }

    @ViewBuilder
    private var tiles: some View {
        tile(episodesValue, "Episodes")
        tile(filmsValue, "Films")
        tile(Text("\(hours.formatted()) h"), "Past 12 months")
        streakTile
    }

    private var episodesValue: Text { Text(verbatim: stats.totalEpisodeViewings.formatted()) }
    private var filmsValue: Text { Text(verbatim: stats.totalMovieViewings.formatted()) }

    private var streakTile: some View {
        tile(Text(stats.currentStreakDays, format: .number), "Day streak", accent: stats.currentStreakDays >= 2)
    }

    private func tile(_ value: Text, _ label: LocalizedStringKey, accent: Bool = false) -> some View {
        VStack(spacing: 2) {
            value
                .font(.title3.weight(.bold))
                .monospacedDigit()
                .foregroundStyle(accent ? Color.accentColor : Color.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Text(label)
                .font(.caption)
                .foregroundStyle(Color.textSecondary)
                .multilineTextAlignment(.center)
                .lineLimit(2)
        }
        .frame(maxWidth: .infinity, minHeight: 58)
        .padding(.horizontal, 4)
        .background(Color.screenBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

/// One entry of the diary on the profile: the day as a calendar tile, then
/// what was watched.
struct DiaryRow: View {
    let event: WatchEventResponse

    @ScaledMetric(relativeTo: .title3) private var tileWidth: CGFloat = 44
    @ScaledMetric(relativeTo: .title3) private var tileHeight: CGFloat = 48

    var body: some View {
        HStack(spacing: 12) {
            VStack(spacing: 0) {
                Text(event.watchedAt.formatted(.dateTime.month(.abbreviated)).uppercased())
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(Color.accentColor)
                Text(event.watchedAt.formatted(.dateTime.day()))
                    .font(.title3.weight(.bold))
                    .monospacedDigit()
            }
            .frame(minWidth: tileWidth, minHeight: tileHeight)
            .padding(.horizontal, 2)
            .background(Color.screenBackground, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .accessibilityHidden(true)

            PosterView(url: event.posterUrl.flatMap(URL.init(string:)), title: event.primaryTitle)
                .frame(width: 34)
                .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 2) {
                Text(event.primaryTitle)
                    .font(.subheadline.weight(.semibold))
                    .roomyLineLimit()
                Text(verbatim: detail(separator: " · ", place: EpisodePlace.short))
                    .font(.footnote)
                    .foregroundStyle(Color.textSecondary)
                    .roomyLineLimit()
                ViewingReview(event: event)
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: heard.joined(separator: ", ")))
    }

    private var heard: [String] {
        [
            event.primaryTitle,
            detail(separator: ", ", place: EpisodePlace.spoken),
            event.watchedAt.formatted(date: .long, time: .omitted),
        ] + event.reviewHeard + [event.note].compactMap { $0 }
    }

    /// The episode's place is read short and heard in full.
    private func detail(separator: String, place: (String) -> String) -> String {
        var parts: [String] = []
        if let code = event.episodeCode {
            parts.append([place(code), event.episodeName].compactMap { $0 }.joined(separator: separator))
        } else {
            parts.append(String(localized: "Film"))
        }
        if event.rewatch { parts.append(String(localized: "Rewatch")) }
        return parts.joined(separator: separator)
    }
}
