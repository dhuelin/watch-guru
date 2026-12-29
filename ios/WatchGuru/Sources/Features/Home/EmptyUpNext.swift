import SwiftUI
import WatchGuruAPI

/// Up Next with nothing in progress: the first screen after the taste setup
/// for many, so it leads on (#416). The Watchlist's series to start with one
/// tap, else a history to bring; and Search either way.
struct EmptyUpNext<Header: View>: View {

    /// The Up Next / Coming Up switcher, scrolled with the rest.
    let header: Header
    let open: (Int64) -> Void
    /// An import may have put something in Up Next.
    let historyBrought: () async -> Void

    @Environment(Session.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    /// Nil until the first answer, so that the screen settles once.
    @State private var series: [TitleResponse]?
    @State private var bringingHistory = false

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
        // Again on the way back from a title, and when a mark, a sync or the
        // taste setup changed the library.
        .task(id: session.watchRevision) { await load() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await load() } }
        }
        .sheet(isPresented: $bringingHistory, onDismiss: {
            Task {
                await historyBrought()
                await load()
            }
        }) {
            BringHistoryView()
        }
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
                        Button("Bring your history") { bringingHistory = true }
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
                                    .lineLimit(2)
                                    .multilineTextAlignment(.leading)
                            }
                            .frame(width: 112)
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
            let items = try await session.client.library(status: .watchlist, page: 0, size: 50)
            series = Array(items.map(\.title).filter { $0.titleType == .tvSeries }.prefix(10))
        } catch {
            // An offer, not the screen's content: without it the message and
            // its buttons still stand. Not when only cut short, though: then
            // the next load is on its way.
            if !Task.isCancelled { series = series ?? [] }
        }
    }
}
