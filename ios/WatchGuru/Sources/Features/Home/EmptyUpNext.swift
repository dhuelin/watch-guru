import SwiftUI
import WatchGuruAPI

/// Up Next with nothing in progress: the first screen after the taste setup
/// for many, so it leads on (#416). The Watchlist's series to start with one
/// tap, else a history to bring; and Search either way.
struct EmptyUpNext<Header: View>: View {

    /// The Up Next / Coming Up switcher, scrolled with the rest.
    let header: Header
    let open: (Int64) -> Void
    let bringHistory: () -> Void
    /// Up Next is being read again; the Watchlist follows it, so a pull, a
    /// return to the screen or an import reads both.
    let reading: Bool

    @Environment(Session.self) private var session
    @Environment(\.dynamicTypeSize) private var typeSize
    @ScaledMetric(relativeTo: .subheadline) private var scaledPoster: CGFloat = 112
    /// Nil until the first answer, so that the screen settles once.
    @State private var series: [TitleResponse]?

    /// Grows with the text under it, up to 1.5 times, as the cast's photos do.
    private var poster: CGFloat { min(scaledPoster, 168) }

    var body: some View {
        Group {
            if let series {
                content(series)
            } else {
                // The skeleton of the load before stays until it is known
                // what to offer: a shelf that arrives late would push the
                // buttons away under a finger.
                HomeStateScroll(header: header) { SkeletonList() }
            }
        }
        // Again on the way back from a title too.
        .task(id: reading) { if !reading { await load() } }
    }

    private func content(_ series: [TitleResponse]) -> some View {
        ScrollView {
            VStack(spacing: 20) {
                header
                    .padding(.horizontal)
                ContentUnavailableView(
                    "Nothing on the go",
                    systemImage: "play.circle",
                    description: Text("Start a series and it will show up here.")
                )
                .padding(.top, series.isEmpty ? 60 : 8)
                if !series.isEmpty { shelf(series) }
                VStack(spacing: 8) {
                    FindSomethingButton()
                        .controlSize(.large)
                        .buttonBorderShape(.capsule)
                    // For whoever has nothing here yet. With a Watchlist to
                    // start from it would be one offer too many.
                    if series.isEmpty {
                        Button("Bring your history", action: bringHistory)
                            .frame(minHeight: 44)
                    }
                }
                .padding(.horizontal)
            }
            .padding(.vertical, 8)
        }
        .background(Color.screenBackground)
    }

    private func shelf(_ series: [TitleResponse]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            ShelfTitle("Start something from your Watchlist")
                .padding(.horizontal)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) {
                    ForEach(series, id: \.id) { title in
                        Button {
                            open(title.id)
                        } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                PosterView(url: title.posterUrl.flatMap(URL.init(string:)), title: title.primaryTitle)
                                    .accessibilityHidden(true)
                                Text(verbatim: title.primaryTitle)
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(.primary)
                                    .lineLimit(typeSize.isAccessibilitySize ? 4 : 2)
                                    .multilineTextAlignment(.leading)
                            }
                            .frame(width: poster)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .contentMargins(.horizontal, 16, for: .scrollContent)
        }
    }

    private func load() async {
        do {
            // One page, the newest first: enough to find some series among
            // the films. Up Next is series only: a film has no next episode.
            // And only what has begun.
            let items = try await session.client.library(status: .watchlist, page: 0, size: 50)
            series = Array(items.map(\.title)
                .filter { $0.titleType == .tvSeries && ($0.releaseDate ?? .distantPast) <= .now }
                .prefix(10))
        } catch {
            // An offer, not the screen's content: without it the message and
            // its buttons still stand. Not when only cut short, though: then
            // the next load is on its way.
            if !Task.isCancelled { series = series ?? [] }
        }
    }
}
