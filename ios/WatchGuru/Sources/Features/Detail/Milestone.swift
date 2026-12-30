import SwiftUI
import WatchGuruAPI

/// What an episode just watched completed (#482), for the sheet after a mark:
/// its season, the whole series, or everything that has aired so far.
struct Milestone: Equatable {
    enum Kind: Equatable {
        case season(Int)
        case series
        case caughtUp
    }

    let kind: Kind
    /// Whether it has a card to share. Not for being caught up on a series
    /// that goes on: that happens every week.
    var isShared: Bool { kind != .caughtUp }
    /// What is still to come, when nothing that has aired is left to watch.
    var next: NextAiring?

    /// TMDB's words for a series that gets no more episodes.
    private static let over: Set<String> = ["Ended", "Canceled"] // not copy

    /// What watching an episode completed, from the seasons with the mark in
    /// them, or nil when it completed nothing.
    ///
    /// An episode still to air, or without a date, keeps its season open.
    /// Specials are left out, as in the progress the server counts.
    static func after(
        _ episodeId: Int64,
        in seasons: [SeasonResponse],
        productionStatus: String?,
        today: Date = .now,
        calendar: Calendar = .current
    ) -> Milestone? {
        let run = seasons.filter { $0.seasonNumber > 0 }
        guard let season = run.first(where: { season in
            season.episodes.contains { $0.id == episodeId && $0.watched }
        }) else { return nil }
        let episodes = run.flatMap(\.episodes)
        let caughtUp = !episodes.contains { $0.aired && !$0.watched }
        let kind: Kind
        if let productionStatus, over.contains(productionStatus), episodes.allSatisfy(\.watched) {
            kind = .series
        } else if season.episodes.allSatisfy(\.watched) {
            kind = .season(season.seasonNumber)
        } else if caughtUp {
            kind = .caughtUp
        } else {
            return nil
        }
        return Milestone(
            kind: kind,
            next: caughtUp ? NextAiring.find(in: seasons, today: today, calendar: calendar) : nil)
    }
}

/// "You've watched all of season 2", with what comes next and a card of its
/// own to share (#482). Being caught up is said the same way, without one.
struct MilestoneCard: View {
    let milestone: Milestone
    let titleName: String
    let posterUrl: String?

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: milestone.kind == .caughtUp ? "checkmark.circle.fill" : "trophy.fill")
                .font(.title2)
                .foregroundStyle(Color.accentColor)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 6) {
                headline
                    .font(.title3.bold())
                    .accessibilityAddTraits(.isHeader)
                if let next = milestone.next {
                    NextAiringLine(next: next)
                }
                if milestone.isShared {
                    share
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(16)
        .background(Color.cardBackground, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    private var headline: Text {
        switch milestone.kind {
        case .season(let number): Text("You've watched all of season \(number)")
        case .series: Text("You've watched the whole series")
        case .caughtUp: Text("You're all caught up.")
        }
    }

    private var season: String? {
        guard case .season(let number) = milestone.kind else { return nil }
        return String(localized: "Season \(number)")
    }

    private var share: some View {
        let watched = season.map { "\(titleName) · \($0)" } ?? titleName
        return ShareCardLink(
            kind: .log,
            message: String(localized: "Just watched \(watched), tracked with Watch Guru."),
            make: { [card = LogShareCard.Content(watching: season, of: titleName), posterUrl] in
                await LogShareCard.png(card, posterUrl: posterUrl)
            }
        ) {
            Label("Share", systemImage: "square.and.arrow.up")
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
    }
}
