import SwiftUI
import WatchGuruAPI

/// When a series' next episode arrives (#384), for the line on its title
/// screen: "Next episode in 3 days", or "Season 3 starts tomorrow" for a
/// season's first episode. From the air dates the screen already loads.
struct NextAiring: Equatable {
    let seasonNumber: Int
    /// The first episode of its season, said as the season starting.
    let isPremiere: Bool
    /// The local day it airs.
    let day: Date
    /// 0 today, 1 tomorrow.
    let daysAway: Int

    /// The earliest episode airing today or later, by the person's own day.
    /// Not the server's `aired`, which turns at the server's midnight (UTC):
    /// west of it, tomorrow's episode would already count as aired tonight.
    /// Specials are left out: they are not part of the run anyone waits for.
    /// So is an episode already watched.
    static func find(in seasons: [SeasonResponse], today: Date = .now, calendar: Calendar = .current) -> NextAiring? {
        let start = calendar.startOfDay(for: today)
        let upcoming = seasons
            .filter { $0.seasonNumber > 0 }
            .flatMap(\.episodes)
            .compactMap { episode -> (episode: EpisodeResponse, day: Date)? in
                guard !episode.watched, let airDate = episode.airDate else { return nil }
                // Air dates are calendar days, sent as UTC midnight.
                let day = ComingUpEntry.localDay(fromUTCMidnight: airDate, calendar: calendar)
                return day >= start ? (episode, day) : nil
            }
        guard let next = upcoming.min(by: {
            ($0.day, $0.episode.seasonNumber, $0.episode.episodeNumber)
                < ($1.day, $1.episode.seasonNumber, $1.episode.episodeNumber)
        }) else { return nil }
        return NextAiring(
            seasonNumber: next.episode.seasonNumber,
            isPremiere: next.episode.episodeNumber == 1,
            day: next.day,
            daysAway: calendar.dateComponents([.day], from: start, to: next.day).day ?? 0
        )
    }

    /// "today", "tomorrow", "in 3 days", in the language the screens are in.
    /// Named only for today and tomorrow, as on Android: "in 2 days" rather
    /// than the "day after tomorrow" some languages have a word for.
    var relative: String {
        let formatter = RelativeDateTimeFormatter()
        formatter.dateTimeStyle = daysAway <= 1 ? .named : .numeric
        formatter.unitsStyle = .full
        formatter.formattingContext = .middleOfSentence
        return formatter.localizedString(from: DateComponents(day: daysAway))
    }

    /// The day, with the year when it is far off in another year.
    func dayText(wide: Bool, calendar: Calendar = .current, now: Date = .now) -> String {
        var style = Date.FormatStyle.dateTime
            .weekday(wide ? .wide : .abbreviated).day().month(wide ? .wide : .abbreviated)
        if daysAway > 60, calendar.component(.year, from: day) != calendar.component(.year, from: now) {
            style = style.year()
        }
        return day.formatted(style)
    }

    var sentence: String {
        isPremiere
            ? String(localized: "Season \(seasonNumber) starts \(relative)")
            : String(localized: "Next episode \(relative)")
    }
}

/// The countdown line on a series' title screen and under a milestone: what is coming, and on which day.
struct NextAiringLine: View {
    let next: NextAiring

    var body: some View {
        // Muted like other secondary facts: the accent belongs to the button
        // above (docs/DESIGN.md "Colour").
        Label {
            Text(verbatim: "\(next.sentence) · \(next.dayText(wide: false))")
        } icon: {
            Image(systemName: "calendar.badge.clock")
        }
        .font(.subheadline)
        .foregroundStyle(Color.textSecondary)
        // Heard in full, without the dot.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: "\(next.sentence), \(next.dayText(wide: true))"))
    }
}
