import Charts
import SwiftUI
import WatchGuruAPI

/// What a person has watched, as figures rather than a list.
///
/// Everything here is computed server-side over the append-only event log, so
/// this screen renders one answer rather than doing arithmetic of its own —
/// which is what keeps the hero figure and the breakdowns from disagreeing.
struct StatsView: View {

    @Environment(Session.self) private var session
    @State private var model: StatsModel?
    @State private var bringingHistory = false

    var body: some View {
        Group {
            if let model {
                switch model.state {
                case .loading:
                    StatsSkeleton()
                case .failed(let failure):
                    FailureView(failure: failure) { Task { await model.load() } }
                case .content(let stats), .refreshing(let stats):
                    content(stats: stats, model: model)
                case .empty:
                    ContentUnavailableView {
                        Label("Nothing watched yet", systemImage: "chart.bar")
                    } description: {
                        Text("Mark something watched and this fills in.")
                    } actions: {
                        FindSomethingButton()
                        BringHistoryButton { bringingHistory = true }
                    }
                }
            } else {
                StatsSkeleton()
            }
        }
        .navigationTitle("Statistics")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            if model == nil {
                let created = StatsModel(client: session.client)
                model = created
                await created.load()
            }
        }
        .sheet(isPresented: $bringingHistory) { BringHistoryView() }
        // An import or a sync has ended, maybe after its sheet was closed:
        // the screen may no longer be empty.
        .onChange(of: session.watchRevision) {
            guard let model, case .empty = model.state else { return }
            Task { await model.load() }
        }
        .screenView(.stats)
    }

    private func content(stats: WatchStats, model: StatsModel) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                // One filter row above everything it scopes, rather than a
                // control per section: every figure below moves together.
                Picker("Period", selection: Binding(
                    get: { model.period },
                    set: { period in Task { await model.select(period) } }
                )) {
                    ForEach(StatsPeriod.allCases) { period in
                        Text(period.label).tag(period)
                    }
                }
                .pickerStyle(.segmented)

                if stats.totalMinutes == 0 {
                    // A period with nothing in it is a real answer, not an
                    // error, and must not look like a screen full of zeroes.
                    Text("Nothing watched in this period.")
                        .font(.body)
                        .foregroundStyle(Color.textSecondary)
                    FindSomethingButton()
                    StreakTiles(stats: stats)
                    if let byDay = stats.byDay {
                        ActivityGrid(byDay: byDay)
                    }
                } else {
                    HeroCard(stats: stats, period: model.period)
                    StreakTiles(stats: stats)

                    if let byDay = stats.byDay {
                        ActivityGrid(byDay: byDay)
                    }

                    // One month is not a shape, and a single bar is a chart
                    // pretending to be one.
                    let months = MonthlyBreakdown.filled(stats.byMonth)
                    if months.count > 1 {
                        SectionHeading(String(localized: "By month"))
                        MonthlyChart(months: months)
                    }

                    Breakdown(heading: String(localized: "Most watched"), buckets: stats.topTitles)
                    Breakdown(heading: String(localized: "By genre"), buckets: stats.byGenre)
                    // Only for those who watch any (#263); nil from an older server.
                    if let anime = stats.anime, anime.viewings > 0 {
                        AnimeTiles(anime: anime, totalMinutes: stats.totalMinutes)
                    }
                    Breakdown(heading: String(localized: "By service"), buckets: stats.byService)
                }
            }
            .padding()
        }
        .readableWidth()
    }
}

/// The headline, as a card people want to share: how much of their life
/// this is, in one big number.
///
/// Hours past a day's worth, because "12,480 minutes" is a number nobody can
/// feel, and days past that. No `monospacedDigit` — equal-width digits make a
/// large standalone figure look loose.
private struct HeroCard: View {
    let stats: WatchStats
    let period: StatsPeriod

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            // Named, because "30 h" on its own could be anything: a streak, a
            // goal, a single title.
            Text("Time watched · \(period.label)")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(Color.accentColor)
                .textCase(.uppercase)

            HeroFigure(minutes: stats.totalMinutes)

            // From two days up, so the sentence never needs a singular.
            if stats.totalMinutes >= 2 * 24 * 60 {
                Text("That's \(stats.totalMinutes / (24 * 60)) days of stories.")
                    .font(.subheadline)
            }

            // One key, not two halves joined with +: a String sum is shown
            // verbatim, and a translator cannot reorder half a sentence.
            Text("\(stats.distinctTitles) titles · \(stats.totalMovieViewings) films · \(stats.totalEpisodeViewings) episodes")
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)

            // From two hours up: the message has no singular form, and "0
            // hours" is nothing to share.
            if stats.totalMinutes >= 120 {
                ShareCardLink(kind: .stats, message: shareMessage, make: { [stats, period] in
                    await StatsShareCard.png(stats: stats, period: period)
                }) {
                    Label("Share", systemImage: "square.and.arrow.up")
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(.background, in: Capsule())
                }
                .padding(.top, 8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(20)
        .background(Color.accentColor.opacity(0.16), in: RoundedRectangle(cornerRadius: 22, style: .continuous))
    }

    private var shareMessage: String {
        String(localized: "\(stats.totalMinutes / 60) hours of films and series, tracked with Watch Guru.")
    }
}

/// "312 h", or minutes under an hour.
private struct HeroFigure: View {
    let minutes: Int64

    @ScaledMetric(relativeTo: .largeTitle) private var size: CGFloat = 56

    var body: some View {
        (minutes >= 60 ? Text("\(minutes / 60) h") : Text("\(minutes) min"))
            .font(.system(size: size, weight: .heavy))
            .minimumScaleFactor(0.6)
            .lineLimit(1)
    }
}

/// The stats as a story-sized card (#257): the big number, what it is made
/// of, the streak and the top genres.
private struct StatsShareCard: View {
    let stats: WatchStats
    let period: StatsPeriod

    @MainActor
    static func png(stats: WatchStats, period: StatsPeriod) -> Data? {
        ShareCardRenderer.png(of: StatsShareCard(stats: stats, period: period))
    }

    var body: some View {
        ShareCardCanvas {
            VStack(alignment: .leading, spacing: 14) {
                Text("Time watched · \(period.label)")
                    .font(.system(size: 16, weight: .semibold))
                    .textCase(.uppercase)
                    .foregroundStyle(Color.accentColor)
                (stats.totalMinutes >= 60 ? Text("\(stats.totalMinutes / 60) h") : Text("\(stats.totalMinutes) min"))
                    .font(.system(size: 92, weight: .heavy))
                    .minimumScaleFactor(0.5)
                    .lineLimit(1)
                if stats.totalMinutes >= 2 * 24 * 60 {
                    Text("That's \(stats.totalMinutes / (24 * 60)) days of stories.")
                        .font(.system(size: 20, weight: .semibold))
                }
                Text("\(stats.distinctTitles) titles · \(stats.totalMovieViewings) films · \(stats.totalEpisodeViewings) episodes")
                    .font(.system(size: 16))
                    .foregroundStyle(Color.textSecondary)

                // From two days up, so the sentence never needs a singular.
                if stats.longestStreakDays >= 2 {
                    HStack(spacing: 10) {
                        Image(systemName: "flame.fill")
                            .foregroundStyle(Color.accentColor)
                        Text("Longest streak: \(stats.longestStreakDays) days")
                    }
                    .font(.system(size: 18, weight: .semibold))
                    .padding(.top, 18)
                }

                let genres = stats.byGenre.prefix(3)
                if !genres.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Top genres")
                            .font(.system(size: 14, weight: .semibold))
                            .textCase(.uppercase)
                            .foregroundStyle(Color.textSecondary)
                        ForEach(Array(genres.enumerated()), id: \.offset) { index, genre in
                            HStack(spacing: 12) {
                                Text(verbatim: "\(index + 1)")
                                    .font(.system(size: 22, weight: .heavy))
                                    .foregroundStyle(Color.accentColor)
                                    .frame(width: 22, alignment: .leading)
                                Text(verbatim: genre.label)
                                    .font(.system(size: 22, weight: .semibold))
                                    .lineLimit(1)
                            }
                        }
                    }
                    .padding(.top, 18)
                }
            }
        }
    }
}

private struct StreakTiles: View {
    let stats: WatchStats

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                StatTile(value: "\(stats.currentStreakDays)", label: String(localized: "Day streak"))
                StatTile(value: "\(stats.longestStreakDays)", label: String(localized: "Longest streak"))
            }
            // The rule, stated. A streak whose arithmetic is a mystery feels
            // arbitrary, and an arbitrary streak is worse than none.
            Text("A streak counts consecutive days with at least one viewing. Yesterday still counts, so it does not break before the day is out.")
                .font(.caption2)
                .foregroundStyle(Color.textSecondary)
        }
    }
}

/// Every day of the last 26 weeks, darker where more was watched.
///
/// One hue in four steps of opacity, so it reads in both appearances and
/// without colour vision: the steps differ in lightness. VoiceOver gets one
/// sentence instead of 182 cells.
private struct ActivityGrid: View {
    let byDay: [DayBucket]

    var body: some View {
        let columns = DailyActivity.columns(byDay: byDay, today: .now, calendar: .current)

        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                SectionHeading(String(localized: "Every day you watched"))
                Spacer()
                Text("Last 26 weeks")
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
            }

            HStack(spacing: 3) {
                ForEach(Array(columns.enumerated()), id: \.offset) { _, week in
                    VStack(spacing: 3) {
                        ForEach(Array(week.enumerated()), id: \.offset) { _, cell in
                            RoundedRectangle(cornerRadius: 2, style: .continuous)
                                .fill(fill(cell))
                                .aspectRatio(1, contentMode: .fit)
                        }
                    }
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(
                "Watched on \(DailyActivity.activeDays(columns)) of the last \(DailyActivity.totalDays(columns)) days"
            )

            HStack(spacing: 4) {
                Spacer()
                Text("Less")
                ForEach(0..<4) { level in
                    RoundedRectangle(cornerRadius: 2, style: .continuous)
                        .fill(fill(level: level))
                        .frame(width: 10, height: 10)
                }
                Text("More")
            }
            .font(.caption2)
            .foregroundStyle(Color.textSecondary)
            .accessibilityHidden(true)
        }
    }

    private func fill(_ cell: DailyActivity.Cell) -> AnyShapeStyle {
        cell.day == nil ? AnyShapeStyle(Color.clear) : fill(level: cell.level)
    }

    private func fill(level: Int) -> AnyShapeStyle {
        switch level {
        case 0: AnyShapeStyle(.quaternary)
        case 1: AnyShapeStyle(Color.accentColor.opacity(0.35))
        case 2: AnyShapeStyle(Color.accentColor.opacity(0.65))
        default: AnyShapeStyle(Color.accentColor)
        }
    }
}

/// Anime on its own (#263): its hours, and its share of the period's watching.
private struct AnimeTiles: View {
    let anime: Bucket
    let totalMinutes: Int64

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeading(String(localized: "Anime"))
            HStack(spacing: 12) {
                StatTile(value: String(localized: "\(anime.minutes / 60) h"),
                         label: String(localized: "\(anime.viewings) viewings"))
                StatTile(value: shareText, label: String(localized: "Of your watch time"))
            }
        }
    }

    /// In the locale's own form; a sliver still shows as "< 1 %", not "0 %".
    private var shareText: String {
        let fraction = totalMinutes > 0 ? Double(anime.minutes) / Double(totalMinutes) : 0
        let percent = FloatingPointFormatStyle<Double>.Percent().precision(.fractionLength(0))
        if fraction > 0, fraction < 0.01 {
            return String(localized: "< \(0.01.formatted(percent))")
        }
        return fraction.formatted(percent)
    }
}

/// A number is the chart, where there is only one number.
private struct StatTile: View {
    let value: String
    let label: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value).font(.title2.weight(.semibold))
            Text(label).font(.caption).foregroundStyle(Color.textSecondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(label): \(value)")
    }
}

/// Hours watched per calendar month.
///
/// One hue for every bar, deliberately: colouring bars darker-where-bigger
/// double-encodes what the bar length already says, and months are a sequence
/// rather than categories that need telling apart. No number above every bar
/// either — the busiest is named, and the whole chart carries a spoken summary
/// so every value is reachable without seeing it.
private struct MonthlyChart: View {
    let months: [MonthBucket]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let busiest = MonthlyBreakdown.busiest(months) {
                Text("Busiest month: \(MonthlyBreakdown.label(busiest)) · \(busiest.minutes / 60) h")
                    .font(.caption)
                    .foregroundStyle(Color.textSecondary)
            }

            Chart(months, id: \.self) { bucket in
                BarMark(
                    x: .value("Month", MonthlyBreakdown.label(bucket)),
                    y: .value("Hours", MonthlyBreakdown.hours(bucket))
                )
                .cornerRadius(4)
                .foregroundStyle(Color.accentColor)
            }
            .chartYAxis {
                // Hairline grid one shade off the surface; a heavy rule would
                // outshout the data it is there to support.
                AxisMarks { _ in
                    AxisGridLine().foregroundStyle(.quaternary) // a11y: glyph
                    AxisValueLabel()
                }
            }
            // The unit, said once on the axis rather than after every tick.
            .chartYAxisLabel("Hours")
            .frame(height: 160)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(MonthlyBreakdown.spokenSummary(months))
        }
    }
}

/// A ranked list with a proportion bar, not another palette.
///
/// Genres and services are identities; giving each a colour would spend eight
/// hues saying what the order already says.
private struct Breakdown: View {
    let heading: String
    let buckets: [Bucket]

    var body: some View {
        if !buckets.isEmpty {
            let peak = max(buckets.map(\.minutes).max() ?? 1, 1)

            VStack(alignment: .leading, spacing: 12) {
                SectionHeading(heading)
                ForEach(buckets, id: \.label) { bucket in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text(bucket.label).font(.subheadline).roomyLineLimit()
                            Spacer()
                            Text("\(bucket.minutes / 60) h")
                                .font(.subheadline)
                                .foregroundStyle(Color.textSecondary)
                        }
                        ProgressView(value: Double(bucket.minutes), total: Double(peak))
                            .tint(Color.accentColor)
                    }
                    // The bar is a picture of the figure beside it, so it says
                    // nothing extra to VoiceOver.
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("\(bucket.label), \(bucket.minutes / 60) hours")
                }
            }
        }
    }
}

private struct SectionHeading: View {
    let text: String

    init(_ text: String) {
        self.text = text
    }

    var body: some View {
        Text(text).font(.headline)
    }
}
