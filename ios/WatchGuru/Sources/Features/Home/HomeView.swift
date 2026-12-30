import StoreKit
import SwiftUI
import WatchGuruAPI

/// Up Next: what to put on now.
///
/// One row per series in progress, most recently watched first, each with the
/// episode to play and the action that records it.
struct HomeView: View {

    @Environment(Session.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var model: HomeModel?
    @State private var comingUp: ComingUpModel?
    /// Up next or Coming up, remembered per device like Coming up's layout.
    @AppStorage("home.section") private var section = HomeSection.upNext
    /// The month whose wrap card was hidden ("2026-11"), so it stays hidden (#257).
    @AppStorage("home.wrapDismissed") private var wrapDismissed = ""
    /// The series the user chose, the same state at both widths: shown beside
    /// the list at regular width, pushed at compact width. Shared so that
    /// resizing a window across the boundary keeps where the user was instead
    /// of dropping it.
    @State private var chosen: Int64?
    /// The last `watchRevision` this screen has caught up with, including the
    /// ones it caused itself, which need no reload.
    @State private var seenWatchRevision = 0
    /// A series opened from a notification or the widget (#225, #226). Shown
    /// beside the list at regular width even when it is not on Up Next.
    @State private var linked: Int64?
    /// The history import, opened from an empty Up Next (#416).
    @State private var bringingHistory = false
    @Environment(\.requestReview) private var requestReview
    /// Whether Home is the tab in front.
    @State private var inFront = false
    /// How often an open Up Next re-reads itself, to pick up syncs.
    private static let quietRefreshInterval = Duration.seconds(120)

    private let openLibrary: () -> Void

    /// - Parameter openLibrary: shows the Library tab.
    init(openLibrary: @escaping () -> Void) {
        self.openLibrary = openLibrary
    }

    /// Its own navigation container, unlike the other tabs: at regular width
    /// Up Next is a list with the chosen series beside it, the way Mail shows
    /// a message beside the inbox, because marking the next episode and
    /// seeing the season are one task. Compact width pushes, as before.
    var body: some View {
        container
            // Here rather than in the empty screen that offers it: the first
            // rows of an import put cards on Up Next, and would take the
            // sheet away with the empty screen while the rest is still being
            // read. So would a change of width.
            .sheet(isPresented: $bringingHistory, onDismiss: {
                Task { await model?.load() }
            }) {
                BringHistoryView()
            }
    }

    @ViewBuilder
    private var container: some View {
        if sizeClass == .regular {
            NavigationSplitView {
                main
            } detail: {
                NavigationStack {
                    if let shown {
                        TitleDetailView(titleId: shown)
                            // A new screen per series, not one screen whose
                            // model is still the previous series'.
                            .id(shown)
                    } else {
                        ContentUnavailableView(
                            "Choose a series",
                            systemImage: "play.circle",
                            description: Text("Pick a series to see its episodes and where to watch it.")
                        )
                    }
                }
            }
        } else {
            NavigationStack(path: Binding(
                get: { chosen.map { [$0] } ?? [] },
                set: { chosen = $0.last }
            )) {
                main
                    // Once, at the root, so a series pushed from a link (#225)
                    // opens whatever state the list is in: loading on a cold
                    // launch from a notification, offline, or empty.
                    .navigationDestination(for: Int64.self) { TitleDetailView(titleId: $0) }
            }
        }
    }

    /// What the detail column shows: the chosen series while it is still on
    /// the list, otherwise the first one. A series that was finished, and so
    /// left Up Next, does not linger beside a list it is no longer on, and the
    /// column is never empty while the list is not.
    private var shown: Int64? {
        // Coming up lists series that may have nothing to watch yet, so its
        // choice stands on its own, and with none made the column says so
        // rather than showing an unrelated Up Next series.
        if section == .comingUp { return chosen }
        let entries = model?.state.value ?? []
        if let chosen, chosen == linked || entries.contains(where: { $0.titleId == chosen }) { return chosen }
        return entries.first?.titleId
    }

    private var main: some View {
        Group {
            switch section {
            case .upNext:
                if let model {
                    content(model)
                        .offersNotifications(when: readyForNotifications(model))
                } else {
                    HomeStateScroll(header: sectionPicker) { SkeletonList() }
                }
            case .comingUp:
                if let comingUp {
                    // Choosing a series sets `chosen`: beside the list at
                    // regular width, pushed through the path at compact.
                    if sizeClass == .regular {
                        ComingUpView(model: comingUp, header: sectionPicker) { chosen = $0 }
                    } else {
                        ComingUpView(model: comingUp, header: sectionPicker) { chosen = $0 }
                    }
                } else {
                    HomeStateScroll(header: sectionPicker) { SkeletonList() }
                }
            }
        }
        .navigationTitle(section == .upNext ? "Up Next" : "Coming Up")
        .sensoryFeedback(.selection, trigger: section)
        .task(id: section) {
            guard section == .comingUp else { return }
            // The calendar is open, so the widget gets this hour's answer too.
            Task { await session.offline.refreshComingUpWidget() }
            if let comingUp {
                // A first load cut short by switching away is tried again.
                if comingUp.state.value == nil { await comingUp.load() }
            } else {
                let created = ComingUpModel(client: session.client)
                comingUp = created
                await created.load()
            }
        }
        // A series chosen on one half means nothing on the other.
        .onChange(of: section) {
            chosen = nil
            linked = nil
        }
        .onAppear { inFront = true }
        .onDisappear { inFront = false }
        // The end of a series, with its Undo gone (#430). Only over the list
        // itself: elsewhere the user is in the middle of something.
        .onChange(of: model?.seriesFinished) { _, count in
            guard let count, count > 0, inFront, scenePhase == .active else { return }
            if ReviewPrompt().shouldAsk() { requestReview() }
        }
        // The Coming up widget's header (#281).
        .onChange(of: DeepLinks.shared.pendingComingUp, initial: true) { _, pending in
            guard pending else { return }
            DeepLinks.shared.pendingComingUp = false
            section = .comingUp
        }
        // A link from a notification or the widget: show that series, from
        // whichever half is up (both push and show `chosen`).
        .onChange(of: DeepLinks.shared.pendingTitleId, initial: true) { _, id in
            guard let id else { return }
            DeepLinks.shared.pendingTitleId = nil
            linked = id
            chosen = id
        }
        .task {
            if model == nil {
                let created = HomeModel(client: session.client, offline: session.offline)
                created.undo = session.undo
                seenWatchRevision = session.watchRevision
                created.onWatched = { [session] in
                    session.watchRevision += 1
                    seenWatchRevision = session.watchRevision
                }
                model = created
                let dismissed: @MainActor () -> String = { wrapDismissed }
                async let wrap: Void = created.loadWrap(dismissed: dismissed)
                await created.load()
                await wrap
            } else if let model, model.wantsAnswer {
                // A first load cut short (the screen went away, or the app
                // went inactive for a launch prompt) is tried again (#298).
                await model.load()
            }
        }
        // A mark made on a title screen, beside this list on an iPad or behind
        // it on a phone, so the card stops offering an episode already
        // recorded.
        .task(id: session.watchRevision) {
            guard session.watchRevision > seenWatchRevision, let model else { return }
            seenWatchRevision = session.watchRevision
            // Not quietly, if there was nothing: "they go to Up Next" must
            // not be followed by a screen that says there is nothing (#416).
            await model.load(quiet: false)
        }
        // Up Next goes stale while the app is in the background: an episode
        // marked on another device, or from the widget, is still offered here,
        // and marking it again records a rewatch nobody meant. Coming back to
        // the foreground is when that row is most likely to be wrong and about
        // to be tapped. onChange rather than .task(id:), so the first
        // appearance is not loaded twice.
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active else { return }
            if let model {
                Task { await model.load() }
                // A new month may have begun since the app was last in front.
                Task { await model.loadWrap(dismissed: { wrapDismissed }) }
            }
            if let comingUp { Task { await comingUp.load() } }
        }
        // Plex, Jellyfin, Emby and Trakt record episodes on the server while
        // this screen is open, with nothing telling the app. While Up Next is
        // on screen and the app in front, it re-reads quietly every couple of
        // minutes, so a synced episode leaves the queue without a pull. The
        // task ends when the screen goes away or the app goes to the
        // background, and starts again on the way back.
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            while !Task.isCancelled {
                try? await Task.sleep(for: Self.quietRefreshInterval)
                guard !Task.isCancelled, let model else { return }
                // Coming Up is air dates, which move in days, not minutes.
                if section == .upNext { await model.load() }
            }
        }
        .screenView(.home)
    }

    /// Up Next or Coming Up. The first thing inside each half's scroll view
    /// rather than a safe-area inset over it: an inset took the large title's
    /// place and hid it until a pull to refresh, as it did on Library (#118).
    /// Now the title shows, the switcher sits under it and scrolls away with
    /// the content, and the title collapses into the bar on scroll.
    /// The switcher, with last month's wrap under it in a month's first week.
    private func upNextHeader(_ model: HomeModel) -> some View {
        VStack(spacing: 12) {
            sectionPicker
            if offersNotifications(model) {
                NotificationAskCard()
            }
            if let wrap = model.wrap {
                wrapCard(wrap, model: model)
            }
        }
    }

    /// From the first episode marked: before that, what there is to be
    /// notified about is not there yet.
    private func readyForNotifications(_ model: HomeModel) -> Bool {
        model.state.value?.isEmpty == false && ReviewPrompt().hasRecorded
    }

    private func offersNotifications(_ model: HomeModel) -> Bool {
        session.notifications.isOffered && readyForNotifications(model)
    }

    private func wrapCard(_ wrap: MonthlyWrapResponse, model: HomeModel) -> some View {
        MonthlyWrapCard(wrap: wrap) {
            wrapDismissed = MonthlyWrapCard.key(wrap)
            withAnimation { model.dismissWrap() }
        }
    }

    private var sectionPicker: some View {
        Picker("Home", selection: $section) {
            Text("Up Next").tag(HomeSection.upNext)
            Text("Coming Up").tag(HomeSection.comingUp)
        }
        .pickerStyle(.segmented)
        .padding(.bottom, 4)
    }

    @ViewBuilder
    private func content(_ model: HomeModel) -> some View {
        if let entries = model.state.value, !entries.isEmpty {
            if sizeClass == .regular {
                List {
                    // The switcher as the list's first row, so it scrolls
                    // away with the cards. The section inset lines it up
                    // with them sideways; the top margin below keeps it
                    // where Coming Up and the loading state put it.
                    sectionPicker
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                        .listSectionSeparator(.hidden)
                    if offersNotifications(model) {
                        NotificationAskCard()
                            .padding(.bottom, 12)
                            .listRowInsets(EdgeInsets())
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                    if let wrap = model.wrap {
                        wrapCard(wrap, model: model)
                            .listRowInsets(EdgeInsets())
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                    rows(entries, model: model)
                    if MoreInLibrary.isNeeded(entries) {
                        MoreInLibrary(open: openLibrary)
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                }
                .cardList()
                .environment(\.defaultMinListHeaderHeight, 0)
                .contentMargins(.top, 8, for: .scrollContent)
                .pullToRefresh { await model.load() }
            } else {
                UpNextShelves(entries: entries, model: model, header: upNextHeader(model), openLibrary: openLibrary)
                    .pullToRefresh { await model.load() }
            }
        } else if model.nothingOnTheGo, !session.libraryFilling {
            EmptyUpNext(header: upNextHeader(model), open: { id in
                // Not on this list, and still to be shown beside it.
                linked = id
                chosen = id
            }, bringHistory: { bringingHistory = true }, reading: model.isReading)
            .pullToRefresh {
                await model.load()
            }
        } else {
            HomeStateScroll(header: upNextHeader(model)) {
                switch model.state {
                case .loading:
                    SkeletonList()
                case .failed(let failure):
                    FailureView(failure: failure) { Task { await model.load() } }
                default:
                    // Empty, with the taste setup's last answers on their way.
                    SkeletonList()
                }
            }
            .pullToRefresh { await model.load() }
        }
    }

    private func rows(_ entries: [UpNextResponse], model: HomeModel) -> some View {
        ForEach(entries, id: \.titleId) { entry in
            // The series shown beside the list is marked on its card, since a
            // card's own background replaces the list's selection highlight.
            CardRow(highlighted: sizeClass == .regular && entry.titleId == shown) {
                Group {
                    if sizeClass == .regular {
                        UpNextRow(
                            entry: entry,
                            done: model.marking.contains(entry.nextEpisodeId),
                            isSelected: entry.titleId == shown,
                            select: { chosen = entry.titleId }
                        ) {
                            Task { await model.markWatched(entry) }
                        }
                    } else {
                        NavigationLink(value: entry.titleId) {
                            UpNextRow(
                                entry: entry,
                                done: model.marking.contains(entry.nextEpisodeId)
                            ) {
                                Task { await model.markWatched(entry) }
                            }
                        }
                    }
                }
                // The same call as the row's button, through the offline
                // queue; the button stays, since a swipe is never found by
                // someone who was not shown it. From the trailing edge, as
                // on the title screen's episodes, where the leading one
                // belongs to going back: one direction to learn for marking.
                // No full swipe while a mark runs: the mark is not offered
                // then, and a second quick swipe would set the series aside.
                .swipeActions(edge: .trailing, allowsFullSwipe: !model.marking.contains(entry.nextEpisodeId)) {
                    if !model.marking.contains(entry.nextEpisodeId) {
                        Button {
                            Task { await model.markWatched(entry, source: .swipe) }
                        } label: {
                            Label("Mark watched", systemImage: "checkmark.circle")
                        }
                        .tint(.accentColor)
                    }
                    // In their statuses' colours: these take the series off
                    // the list (#458). A full swipe is always the mark.
                    if entry.libraryItemId != nil {
                        Button {
                            Task { await model.setAside(entry, as: .onHold) }
                        } label: {
                            Label("Put on hold", systemImage: "pause.circle")
                        }
                        .tint(Color.cautionFill)
                        Button {
                            Task { await model.setAside(entry, as: .dropped) }
                        } label: {
                            Label("Drop", systemImage: "xmark.circle")
                        }
                        .tint(Color.negativeFill)
                    }
                }
                // The swipe's action in a long-press menu too, where it can
                // be found (HIG: Context menus, #229).
                .upNextMenu(entry, model: model)
            }
        }
    }
}

/// A loading, failed or empty state under the switcher, in a scroll view
/// like the content it stands in for, so the large title shows and collapses
/// the same way in every state and pull to refresh works there too.
struct HomeStateScroll<Header: View, Content: View>: View {
    let header: Header
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView {
            VStack(spacing: 8) {
                header
                    .padding(.horizontal)
                content()
                    // The skeleton is a List, which would otherwise draw its
                    // own white box inside the tinted screen.
                    .scrollContentBackground(.hidden)
                    // A list or a centred message needs a height of its own
                    // inside a scroll view.
                    .containerRelativeFrame(.vertical) { height, _ in height * 0.8 }
            }
            .padding(.top, 8)
        }
        .background(Color.screenBackground)
    }
}

/// The two halves of Home: what to watch now, and what is about to air.
enum HomeSection: String {
    case upNext
    case comingUp
}

private struct UpNextRow: View {
    let entry: UpNextResponse
    /// Marked, and the next episode is not here yet.
    let done: Bool
    /// Whether this is the series shown beside the list.
    var isSelected = false
    /// At regular width, chooses this series for the detail column. A real
    /// button around the poster and the text rather than a tap gesture on the
    /// row: it takes keyboard focus and the pointer's highlight, and VoiceOver
    /// reads it as one control, while Mark watched stays a button of its own.
    var select: (() -> Void)?
    let markWatched: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // At accessibility sizes the poster goes above the text rather than
        // beside it, and the lines may wrap: beside it, a title was cut to
        // "The Clockm…" with half the row taken by artwork.
        let large = typeSize.isAccessibilitySize
        let layout = large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 12))

        layout {
            selectable(secondary: true) {
                PosterView(url: entry.posterUrl.flatMap(URL.init(string:)), title: entry.primaryTitle)
                    .frame(width: large ? 96 : 72)
            }

            VStack(alignment: .leading, spacing: 4) {
                selectable {
                    VStack(alignment: .leading, spacing: 4) {
                        UpNextName(entry: entry)

                        Text(episodeLabel())
                            .font(.subheadline)
                            .foregroundStyle(Color.textSecondary)
                            .lineLimit(large ? 3 : 1)
                            .accessibilityLabel(episodeLabel(EpisodePlace.spoken))

                        // Always laid out, hidden when there is nothing to
                        // count, so every queue row is the same height.
                        UpNextProgress(entry: entry, done: done)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }

                Button(action: markWatched) {
                    // A check, as on the title screen: this records the
                    // episode, and play is the WATCHING status's symbol.
                    Group {
                        if done {
                            Label("Watched", systemImage: "checkmark.circle.fill")
                        } else {
                            Label("Mark watched", systemImage: "checkmark.circle")
                        }
                    }
                    .font(.subheadline)
                    // 44 pt with the button's own padding.
                    .frame(minHeight: 30)
                }
                .buttonStyle(.bordered)
                .disabled(done)
                // Names the episode and the series, so VoiceOver says which one
                // is about to be marked rather than just "button".
                .accessibilityLabel("Mark \(EpisodePlace.spoken(entry.nextEpisodeCode)) of \(entry.primaryTitle) watched")
                .accessibilityValue(done ? Text("Watched") : Text(verbatim: ""))
                // With the tap, not with the server's answer.
                .sensoryFeedback(.success, trigger: done) { _, now in now }
            }
        }
        .padding(.vertical, 4)
    }

    /// The content as the select button's label at regular width, or as it
    /// is at compact width, where the whole row is already a link.
    ///
    /// `secondary` is the poster's button, which says the same as the text's:
    /// hidden from VoiceOver and kept out of keyboard focus, so a card is one
    /// stop, not two. Only at regular width; at compact width the content is
    /// left exactly as it was.
    @ViewBuilder
    private func selectable<Content: View>(
        secondary: Bool = false,
        @ViewBuilder _ content: () -> Content
    ) -> some View {
        if let select {
            if secondary {
                Button(action: select) {
                    content().contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHidden(true)
                .focusable(false)
            } else {
                Button(action: select) {
                    content().contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .accessibilityHint(Text("Shows its episodes beside the list"))
            }
        } else {
            content()
        }
    }

    /// The episode's place, read short or heard in full (#381), and its name.
    private func episodeLabel(_ place: (String) -> String = EpisodePlace.short) -> String {
        if let name = entry.nextEpisodeName {
            "\(place(entry.nextEpisodeCode)) · \(name)"
        } else {
            place(entry.nextEpisodeCode)
        }
    }
}

/// Where the series are that Up Next has no room for (#512): one missing from
/// it without a word looks forgotten.
private struct MoreInLibrary: View {
    let open: () -> Void

    /// A full list may not be all there is.
    static func isNeeded(_ entries: [UpNextResponse]) -> Bool {
        entries.count >= WatchGuruClient.upNextLimit
    }

    var body: some View {
        VStack(spacing: 8) {
            Text("Up Next shows up to \(WatchGuruClient.upNextLimit) series. Any others are in Library.")
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
                .multilineTextAlignment(.center)
            // Its own style, or in a list the whole row would be the button.
            Button("Open Library", action: open)
                .buttonStyle(.borderless)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
    }
}

/// Up Next at compact width: the series most recently watched as a row of
/// large episode stills to swipe through, then the rest as a compact queue.
///
/// Artwork first, because people find a show by its picture faster than by
/// its name, and the still is of the very episode the card offers. Each card
/// and each queue row keeps its own Mark watched button; a swipe on a row of
/// a scroll view is not a thing, and the button was always the way people
/// found the action anyway.
private struct UpNextShelves<Header: View>: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let entries: [UpNextResponse]
    let model: HomeModel
    /// The Up Next / Coming Up switcher, scrolled with the shelves.
    let header: Header
    let openLibrary: () -> Void

    /// How many series get a large card. Enough to swipe through, few enough
    /// that the queue below is still in reach.
    // Computed: a generic type cannot have a stored static.
    static var heroCount: Int { 5 }

    var body: some View {
        let hero = Array(entries.prefix(Self.heroCount))
        let queue = Array(entries.dropFirst(Self.heroCount))

        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                header
                    .padding(.horizontal)

                ShelfTitle("Continue watching")
                    .padding(.horizontal)

                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 12) {
                        ForEach(hero, id: \.titleId) { entry in
                            UpNextHeroCard(
                                entry: entry,
                                done: model.marking.contains(entry.nextEpisodeId)
                            ) {
                                Task { await model.markWatched(entry) }
                            }
                            // Lifted with the card's own corners.
                            .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: 18, style: .continuous))
                            .upNextMenu(entry, model: model)
                            // One card and a slice of the next, so it is plain
                            // that the row scrolls.
                            // Capped, so a phone in landscape does not get a
                            // card taller than the screen.
                            .containerRelativeFrame(.horizontal) { width, _ in
                                min(hero.count == 1 ? width : width * 0.82, 480)
                            }
                        }
                    }
                    .scrollTargetLayout()
                }
                .contentMargins(.horizontal, 16, for: .scrollContent)
                .scrollTargetBehavior(.viewAligned)

                if !queue.isEmpty {
                    ShelfTitle("Your queue")
                        .padding(.horizontal)
                        .padding(.top, 12)

                    LazyVStack(spacing: 0) {
                        ForEach(queue, id: \.titleId) { entry in
                            UpNextQueueRow(
                                entry: entry,
                                done: model.marking.contains(entry.nextEpisodeId)
                            ) {
                                Task { await model.markWatched(entry) }
                            }
                            .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: 18, style: .continuous))
                            .upNextMenu(entry, model: model)
                            if entry.titleId != queue.last?.titleId {
                                Divider().padding(.leading, 72)
                            }
                        }
                    }
                    .background(Color.cardBackground, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .padding(.horizontal)
                }

                if MoreInLibrary.isNeeded(entries) {
                    MoreInLibrary(open: openLibrary)
                        .padding(.horizontal)
                }
            }
            .padding(.vertical, 8)
            // The next episode takes the place of the one just marked, and a
            // card that moves is seen to move (#414).
            .animation(reduceMotion ? .easeInOut(duration: 0.2) : .snappy, value: entries.map(\.nextEpisodeId))
        }
        .background(Color.screenBackground)
    }
}

/// One series as a large card: the next episode's still, the series and
/// episode over its darkened lower edge, a strip of progress along the
/// bottom, and the button that records the episode.
private struct UpNextHeroCard: View {
    let entry: UpNextResponse
    /// Marked, and the next episode is not here yet.
    let done: Bool
    let markWatched: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    /// With the one just marked, which the server has not counted here yet.
    private var watched: Int { entry.watched(with: done) }

    var body: some View {
        // At the largest sizes the words go under the picture rather than
        // over it, where they would cover the still and still not fit.
        let textBelow = typeSize >= .xxxLarge

        VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .bottomTrailing) {
                NavigationLink(value: entry.titleId) {
                    ZStack {
                        // Scrim and words as overlays on the still, so they take
                        // its size: as ZStack siblings inside two scroll views the
                        // gradient got no height and shrank to a thin band.
                        StillView(
                            url: entry.nextEpisodeStillUrl.flatMap(URL.init(string:)),
                            fallbackURL: entry.posterUrl.flatMap(URL.init(string:)),
                            title: entry.primaryTitle
                        )
                        .overlay {
                            if !textBelow {
                                LinearGradient(
                                    stops: [
                                        .init(color: .clear, location: 0.35),
                                        .init(color: .black.opacity(0.85), location: 1),
                                    ],
                                    startPoint: .top,
                                    endPoint: .bottom
                                )
                            }
                        }
                        .overlay(alignment: .bottomLeading) {
                            if !textBelow {
                                labels
                                    .foregroundStyle(.white)
                                    .padding(.leading, 14)
                                    .padding(.trailing, 68)
                                    .padding(.bottom, 14)
                            }
                        }
                        .overlay(alignment: .topLeading) {
                            HStack(spacing: 6) {
                                // Large words go under the still: beside the
                                // tag they would not fit on it.
                                (textBelow ? place : badge)
                                    .font(.caption.weight(.bold))
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 4)
                                    .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 8))
                                if entry.isNew(), !textBelow {
                                    TagLabel(text: String(localized: "New"), colour: .black, background: .white).fixedSize()
                                }
                            }
                            .padding(12)
                            .accessibilityHidden(true)
                        }
                        .contentShape(Rectangle())
                        // A new picture with new words, faded in over the old
                        // ones rather than swapped piece by piece. Inside the
                        // link, which stays the same one for VoiceOver.
                        .id(entry.nextEpisodeId)
                        .transition(.opacity)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(accessibilityText)
                .accessibilityAddTraits(.isButton)

                CheckCircleButton(
                    style: .filled,
                    done: done,
                    accessibilityLabel: Text("Mark \(EpisodePlace.spoken(entry.nextEpisodeCode)) of \(entry.primaryTitle) watched")
                ) {
                    markWatched()
                }
                .padding(12)
            }

            if entry.airedEpisodes > 0 {
                ProgressStrip(fraction: Double(watched) / Double(entry.airedEpisodes))
            }

            if textBelow {
                VStack(alignment: .leading, spacing: 6) {
                    labels
                    if entry.left(with: done) > 0 {
                        Text("\(entry.left(with: done)) left")
                            .font(.subheadline)
                            .foregroundStyle(Color.textSecondary)
                    }
                    if entry.isNew() {
                        TagLabel(text: String(localized: "New")).lineLimit(1).minimumScaleFactor(0.5)
                    }
                }
                .padding(14)
                .accessibilityHidden(true)
            }
        }
        .background(Color.cardBackground)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
    }

    private var place: Text { Text(verbatim: EpisodePlace.short(entry.nextEpisodeCode)) }

    /// The episode's place and how many are left.
    private var badge: Text {
        let left = entry.left(with: done)
        return left > 0 ? place + Text(verbatim: " · ") + Text("\(left) left") : place
    }

    private var labels: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(entry.primaryTitle)
                .font(.title3.bold())
                .lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
            // The episode code is on the badge in the still's corner, so the
            // line under the title only names the episode.
            if let name = entry.nextEpisodeName {
                Text(name)
                    .font(.subheadline)
                    .opacity(0.85)
                    .lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
            }
        }
    }

    /// Place and name together, for VoiceOver, which skips the badge.
    private var episodeLine: String {
        let place = EpisodePlace.spoken(entry.nextEpisodeCode)
        return entry.nextEpisodeName.map { "\(place) · \($0)" } ?? place
    }

    private var accessibilityText: Text {
        var text = Text(entry.primaryTitle) + Text(verbatim: ", ") + Text(episodeLine)
        if entry.isNew() {
            text = text + Text(verbatim: ", ") + Text("New")
        }
        if entry.airedEpisodes > 0 {
            text = text + Text(verbatim: ", ")
                + Text("\(watched) of \(entry.airedEpisodes) episodes watched")
        }
        return text
    }
}

/// One series in the queue under the cards: a small poster, the episode,
/// how far in, and the same Mark watched button, outlined.
private struct UpNextQueueRow: View {
    let entry: UpNextResponse
    /// Marked, and the next episode is not here yet.
    let done: Bool
    let markWatched: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    /// The episode's place, read short or heard in full (#381), and its name.
    private func line(_ place: (String) -> String) -> String {
        entry.nextEpisodeName.map { "\(place(entry.nextEpisodeCode)) · \($0)" } ?? place(entry.nextEpisodeCode)
    }

    var body: some View {
        HStack(spacing: 12) {
            NavigationLink(value: entry.titleId) {
                HStack(spacing: 12) {
                    PosterView(url: entry.posterUrl.flatMap(URL.init(string:)), title: entry.primaryTitle)
                        .frame(width: typeSize.isAccessibilitySize ? 64 : 46)

                    VStack(alignment: .leading, spacing: 4) {
                        UpNextName(entry: entry)
                        Text(line(EpisodePlace.short))
                            .font(.subheadline)
                            .foregroundStyle(Color.textSecondary)
                            .lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
                            .accessibilityLabel(line(EpisodePlace.spoken))
                        // Always laid out, hidden when there is nothing to
                        // count, so every queue row is the same height.
                        UpNextProgress(entry: entry, done: done)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            CheckCircleButton(
                style: .outlined,
                done: done,
                accessibilityLabel: Text("Mark \(EpisodePlace.spoken(entry.nextEpisodeCode)) of \(entry.primaryTitle) watched")
            ) {
                markWatched()
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
    }
}

/// How far in, and how many episodes are left.
private struct UpNextProgress: View {
    let entry: UpNextResponse
    let done: Bool

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let watched = entry.watched(with: done)
        let left = entry.left(with: done)
        // Beside large words there is no room for the bar, nor always for them.
        let large = typeSize.isAccessibilitySize
        let layout = large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 8))

        layout {
            ProgressView(
                value: Double(watched),
                total: Double(max(entry.airedEpisodes, 1))
            )
            .opacity(entry.airedEpisodes > 0 ? 1 : 0)
            .accessibilityHidden(entry.airedEpisodes == 0)
            .accessibilityLabel("\(watched) of \(entry.airedEpisodes) episodes watched")
            Text("\(left) left")
                .font(.caption)
                .foregroundStyle(Color.textSecondary)
                .monospacedDigit()
                .fixedSize(horizontal: !large, vertical: false)
                .opacity(left > 0 ? 1 : 0)
                // The bar beside it says as much.
                .accessibilityHidden(true)
        }
    }
}

/// The series' name, with a tag when its next episode is new.
private struct UpNextName: View {
    let entry: UpNextResponse

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let large = typeSize.isAccessibilitySize
        // Under the name before the largest sizes too: a narrow phone would
        // cut the name to a few letters.
        let below = typeSize >= .xLarge
        let layout = below
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 8))

        layout {
            Text(entry.primaryTitle)
                .font(.headline)
                .lineLimit(large ? 3 : 1)
            if entry.isNew() {
                TagLabel(text: String(localized: "New"))
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    // Beside the name, it is the name that gives way.
                    .fixedSize(horizontal: !below, vertical: false)
            }
        }
    }
}

private extension View {

    /// Long-press menu for an Up Next series (#229): the card's own action,
    /// named with the episode it records, and the two ways off this list.
    func upNextMenu(_ entry: UpNextResponse, model: HomeModel) -> some View {
        contextMenu {
            Button {
                Task { await model.markWatched(entry) }
            } label: {
                Label("Mark \(EpisodePlace.short(entry.nextEpisodeCode)) watched", systemImage: "checkmark.circle")
                    .accessibilityLabel(Text("Mark \(EpisodePlace.spoken(entry.nextEpisodeCode)) watched"))
            }
            .disabled(model.marking.contains(entry.nextEpisodeId))
            // Everyone gives up on a series now and then, and clearing it
            // took opening each one (#458). Not with a server that does not
            // say which library entry it is.
            if entry.libraryItemId != nil {
                Divider()
                Button {
                    Task { await model.setAside(entry, as: .onHold) }
                } label: {
                    Label("Put on hold", systemImage: "pause.circle")
                }
                Button {
                    Task { await model.setAside(entry, as: .dropped) }
                } label: {
                    Label("Drop", systemImage: "xmark.circle")
                }
            }
        }
    }
}
