import StoreKit
import SwiftUI
import TipKit
import WatchGuruAPI

struct TitleDetailView: View {

    let titleId: Int64

    @Environment(Session.self) private var session
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var model: TitleDetailModel?
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.requestReview) private var requestReview
    /// Set by the log sheet's Done at a happy moment; asked on dismissal.
    @State private var askForReview = false
    /// "Add to list" open for this title (#256).
    @State private var addingToList: AddToListTarget?
    /// The title's link, while the share sheet is up.
    @State private var sharing: ShareItem?
    /// The last `watchRevision` this screen has caught up with, including the
    /// ones it caused itself, which need no reload.
    @State private var seenWatchRevision = 0
    /// The one-time tip about swiping and holding an episode (#336).
    @State private var showsEpisodeTip = false
    /// The caller's Friends handle when they may recommend; nil hides the action.
    @State private var ownHandle: String?
    /// The title's name while the Recommend sheet is up; kept here so a
    /// reload of the screen underneath cannot empty the sheet.
    @State private var recommending: RecommendTarget?
    /// Bumped when a recommendation went out, for the success haptic.
    @State private var recommendsSent = 0
    /// What to say once the sheet has gone: an alert raised while it is
    /// still up would never appear.
    @State private var afterRecommend: String?
    /// The quizzes about this title; nil until loaded, or when Friends is off.
    @State private var quizzes: [QuizSummaryResponse]?
    /// The main cast; nil until loaded, empty when the provider had none.
    @State private var cast: [CastMemberResponse]?
    @State private var quizRoute: QuizRoute?
    /// In Friends with a profile others can see: nobody else could see a quiz by "only me".
    @State private var canWriteQuiz = false
    /// People the caller follows who watched this title; empty outside Friends.
    @State private var watchers: TitleWatchersResponse?
    @State private var openUser: String?
    /// The episode whose details are up, by id, so the sheet reads the
    /// current state from the list and a mark made in it shows at once.
    @State private var openEpisode: EpisodeRoute?

    /// The title's TMDB page, for Share.
    static func shareURL(for title: TitleResponse) -> URL? {
        let kind = title.titleType == .tvSeries ? "tv" : "movie"
        return URL(string: "https://www.themoviedb.org/\(kind)/\(title.providerId)")
    }

    var body: some View {
        Group {
            if let model {
                switch model.state {
                case .loading, .refreshing:
                    TitleDetailSkeleton()
                case .failed(let failure):
                    FailureView(failure: failure) { Task { await model.load() } }
                case .content(let title):
                    detail(title: title, model: model)
                case .empty:
                    EmptyView()
                }
            } else {
                TitleDetailSkeleton()
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if ownHandle != nil, case .content = model?.state {
                ToolbarItem(placement: .primaryAction) {
                    Button {
                        if case .content(let title) = model?.state {
                            recommending = RecommendTarget(name: title.primaryTitle)
                        }
                    } label: {
                        Label("Recommend", systemImage: "paperplane")
                    }
                }
            }
            // Custom lists (#256), as Music offers "Add to Playlist".
            if case .content(let title) = model?.state {
                ToolbarItem(placement: .primaryAction) {
                    Button {
                        addingToList = AddToListTarget(titleId: titleId, name: title.primaryTitle)
                    } label: {
                        Label("Add to list", systemImage: "text.badge.plus")
                    }
                }
            }
            // Share, as the TV app offers on every title (#234). TMDB's page,
            // the one public page every title has. Last, as the HIG places Share.
            if case .content(let title) = model?.state, let url = Self.shareURL(for: title) {
                ToolbarItem(placement: .primaryAction) {
                    Button("Share", systemImage: "square.and.arrow.up") {
                        sharing = ShareItem(url: url)
                    }
                }
            }
        }
        .shareSheet($sharing, counting: .title)
        .sheet(item: $addingToList) { target in
            AddToListView(target: target)
        }
        .sheet(item: $recommending, onDismiss: {
            // A passing banner and a tap, not an alert to dismiss (#244).
            if let afterRecommend {
                session.undo.notify(afterRecommend)
                recommendsSent += 1
            }
            afterRecommend = nil
        }) { target in
            if let ownHandle {
                NavigationStack {
                    RecommendView(titleId: titleId, titleName: target.name, ownHandle: ownHandle) { count in
                        afterRecommend = String(localized: "Recommended to \(count) people")
                    }
                }
            }
        }
        .sheet(item: Binding(
            get: { model?.loggedEpisode },
            set: { newValue in
                // Closing the sheet sends what it still holds: typically a
                // note typed and not submitted.
                let closing = newValue == nil ? model?.loggedEpisode : nil
                model?.loggedEpisode = newValue
                // After clearing, so the model files it as a closed sheet.
                if let closing { model?.saveReview(closing) }
            }
        ), onDismiss: {
            // Asked only once the log sheet is gone, so the system dialog
            // never lands on top of it (#255).
            if askForReview {
                askForReview = false
                requestReview()
            }
        }) { logged in
            if let model {
                LogSheetView(
                    logged: logged,
                    isMarking: model.isMarking,
                    review: Binding(
                        get: { model.loggedEpisode?.review ?? logged.review },
                        set: { model.loggedEpisode?.review = $0 }
                    ),
                    save: {
                        if let current = model.loggedEpisode {
                            model.saveReview(current)
                        }
                    },
                    markNext: { Task { await model.markNextEpisodeWatched() } },
                    happyMoment: { askForReview = true },
                    posterUrl: model.state.value?.posterUrl
                )
                // The sheet covers the tab's banner, so it carries its own.
                .undoBanner()
            }
        }
        .sheet(item: $openEpisode) { route in
            // The copy taken on opening stands in if the season list fails
            // to reload, so the sheet never goes blank.
            if let model, case .content(let title) = model.state {
                let episode = model.episode(id: route.id) ?? route.snapshot
                EpisodeDetailView(
                    episode: episode,
                    seriesTitle: title.primaryTitle,
                    posterURL: title.posterUrl.flatMap(URL.init(string:)),
                    toggleWatched: { Task { await model.toggleEpisode(episode, offerCatchUp: false) } }
                )
                .undoBanner()
            }
        }
        .navigationDestination(item: $quizRoute) { QuizDestination(route: $quizRoute, value: $0) }
        .navigationDestination(item: $openUser) { UserProfileView(handle: $0) }
        // Again on coming back from a quiz, so the score just taken shows.
        .onAppear {
            Task { quizzes = try? await session.client.quizzes(titleId: titleId, page: 0) }
            // Again too, so someone followed meanwhile shows up.
            Task { if let found = try? await session.client.titleWatchers(titleId: titleId) { watchers = found } }
        }
        // A film rated high (#430). A moment later, so that somebody still
        // choosing between the stars is not interrupted; leaving the screen or
        // another rating calls it off.
        .task(id: model?.filmRatedHigh) {
            guard let model, let moment = model.filmRatedHigh else { return }
            try? await Task.sleep(for: .seconds(2))
            model.filmRatedHighSeen(moment)
            // Asked of the application: the scene phase here is the one from
            // before the wait. Nor over a sheet opened meanwhile.
            guard !Task.isCancelled, UIApplication.shared.applicationState == .active,
                  addingToList == nil, sharing == nil, recommending == nil, openEpisode == nil,
                  ReviewPrompt().shouldAsk() else { return }
            requestReview()
        }
        // Back from the Settings app, the bell shows what iOS now allows.
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active, let model else { return }
            Task { await model.refreshSystemNotifications() }
            Task { await model.makeUpForReads() }
        }
        // What could not be read in a tunnel is read on the way out of it.
        .task {
            for await _ in Reachability.returns() { await model?.makeUpForReads() }
        }
        // The bell turned on while iOS refuses notifications (#225).
        .alert(
            "Notifications are off",
            isPresented: Binding(
                get: { model?.showNotificationsOffInSettings ?? false },
                set: { if !$0 { model?.showNotificationsOffInSettings = false } }
            )
        ) {
            Button("Open Settings") {
                if let url = URL(string: UIApplication.openNotificationSettingsURLString) {
                    openURL(url)
                }
            }
            Button("Not now", role: .cancel) {}
        } message: {
            Text("To hear about new episodes, allow notifications for Watch Guru in Settings.")
        }
        .sensoryFeedback(.success, trigger: recommendsSent)
        .task {
            // Whether Recommend is on offer: only to someone in Friends, who
            // has followers to send it to.
            if let own = try? await session.client.recentSocialStatus().profile, own.guidelinesAccepted, !own.hidden {
                ownHandle = own.handle
                canWriteQuiz = own.visibility != .onlyMe
            }
        }
        .task {
            // Allowed to fail on its own: the screen is complete without it.
            cast = try? await session.client.cast(titleId: titleId)
        }
        .task {
            // The country the offers below are for, so the section can name
            // it. Read once per session rather than per title, and only if
            // Profile has not already put it there.
            if session.region == nil {
                session.region = try? await session.client.profile().region
            }
        }
        .task {
            if model == nil {
                let created = TitleDetailModel(client: session.client, offline: session.offline, titleId: titleId)
                created.undo = session.undo
                seenWatchRevision = session.watchRevision
                created.onChanged = { [session] in
                    session.watchRevision += 1
                    seenWatchRevision = session.watchRevision
                }
                model = created
                await created.load()
            }
        }
        // The offers on this screen are for one country. Changing it in
        // Profile has to reach the screens already loaded, not only the next
        // one opened.
        //
        // .task(id:) rather than .onChange: it cancels the previous load
        // before starting the next, so a request sent before the region
        // changed cannot answer last and put the old country's offers back.
        .task(id: session.profileRevision) {
            guard session.profileRevision > 0, let model else { return }
            await model.load()
        }
        // A mark made on another screen -- the Up Next card beside this one on
        // an iPad -- so this screen stops offering an episode already recorded.
        .task(id: session.watchRevision) {
            guard session.watchRevision > seenWatchRevision, let model else { return }
            seenWatchRevision = session.watchRevision
            await model.refreshWatched()
        }
        // A visit towards the episode tip, once this series has an episode
        // the gestures work on.
        .task(id: hasAiredEpisodes) {
            if hasAiredEpisodes { await GestureTips.countVisit(.episodes) }
        }
        .gestureTip(EpisodeGesturesTip(), name: .episodes, isShown: $showsEpisodeTip)
        .screenView(.title)
    }

    /// Whether the series has an episode to swipe, for its tip.
    private var hasAiredEpisodes: Bool {
        model?.seasons?.seasons.contains { $0.episodes.contains(where: \.aired) } == true
    }

    private func detail(title: TitleResponse, model: TitleDetailModel) -> some View {
        // A List rather than a ScrollView, though it does not look like one:
        // only a List's rows take swipe actions, and the episode rows' swipe
        // to mark watched is the fastest way through a season. Every block
        // above the episodes is one borderless row.
        List {
            TitleHeader(title: title)
            .listRowInsets(EdgeInsets())
            .listRowSeparator(.hidden)
            .listRowBackground(Color.clear)

            Group {
                // Not in the library yet: Add comes first, before any action,
                // because whether it is in the library at all is the first
                // thing somebody arriving from the trending shelf needs to
                // know. (Progress is computed for any series, so the action
                // block below would otherwise come first.)
                if title.library == nil {
                    libraryEntry(title: title, model: model)
                }

                // The one action this screen exists for: the next episode by
                // name, or logging the film.
                if title.titleType == .movie {
                    // A film is watched or it is not: there is no next episode
                    // to offer, so this is the whole of its tracking, and
                    // without it a film could reach the library but never the
                    // history.
                    LogFilmWatchedView(
                        isMarking: model.isMarking,
                        outcome: model.filmLog,
                        log: { day in Task { await model.logFilmWatched(on: day) } },
                        dismissOutcome: { model.clearFilmLog() }
                    )
                    .buttonStyle(.borderless)
                }

                if let progress = model.progress, progress.airedEpisodes > 0 {
                    EpisodeProgressView(
                        progress: progress,
                        isMarking: model.isMarking,
                        notifying: model.bellOn,
                        markNext: { Task { await model.markNextEpisodeWatched() } },
                        setNotifying: { on in Task { await model.setBell(on) } }
                    )
                    .buttonStyle(.borderless)
                } else if let notifying = model.bellOn {
                    // No progress to sit beside (nothing aired yet): the
                    // switch on its own. The only place a series can be muted;
                    // nil means no switch, as a setting that could not be read
                    // would be a guess.
                    Toggle("Notify me about new episodes", isOn: Binding(
                        get: { notifying },
                        set: { on in Task { await model.setBell(on) } }
                    ))
                    .font(.subheadline)
                }

                // When the next episode arrives, for a series still airing (#384).
                if let next = model.seasons.flatMap({ NextAiring.find(in: $0.seasons) }) {
                    NextAiringLine(next: next)
                }

                // Status and rating, for a title already in the library.
                if title.library != nil {
                    libraryEntry(title: title, model: model)
                }

                // Before the overview: where it streams is what decides
                // whether someone watches tonight.
                WhereToWatchView(
                    offers: title.availability,
                    checkedAt: title.availabilityCheckedAt,
                    region: session.region,
                    mine: session.myServices.selected
                )
                .buttonStyle(.borderless)

                if let overview = title.overview {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("About").font(.title3.bold())
                            .accessibilityAddTraits(.isHeader)
                        Text(overview).font(.body).foregroundStyle(Color.textSecondary)
                    }
                }

                if let cast, !cast.isEmpty {
                    CastRow(cast: cast)
                }

                // Who you follow has seen it: the strongest reason to start
                // something, so above the quizzes and the episode list.
                if let watchers, !watchers.watchers.isEmpty {
                    FriendsWatchedSection(found: watchers) { openUser = $0 }
                }

                // After where to watch, before the episodes, which for a long
                // series would bury it.
                if let quizzes, !quizzes.isEmpty || canWriteQuiz {
                    TitleQuizzesSection(titleId: titleId, quizzes: quizzes, canWrite: canWriteQuiz) {
                        quizRoute = $0
                    }
                    .buttonStyle(.borderless)
                }

                // The episode list. For a series this is the screen's real
                // content; everything above it is context.
                if let seasons = model.seasons, !seasons.seasons.isEmpty {
                    Text("Episodes").font(.title3.bold())
                        .accessibilityAddTraits(.isHeader)
                    SeasonEpisodes(
                        seasons: seasons.seasons,
                        selected: model.selectedSeason,
                        nextEpisodeId: model.progress?.nextEpisodeId,
                        fallbackStillURL: (title.backdropUrl ?? title.posterUrl).flatMap(URL.init(string:)),
                        select: { model.selectedSeason = $0 },
                        markWatched: { episode in
                            Task { await model.toggleEpisode(episode) }
                        },
                        markUpTo: { episode in
                            Task { await model.markUpTo(episode) }
                        },
                        markSeason: { season in
                            Task { await model.markSeason(season) }
                        },
                        unmarkSeason: { season in
                            Task { await model.unmarkSeason(season) }
                        },
                        openEpisode: { episode in
                            openEpisode = EpisodeRoute(snapshot: episode)
                        },
                        showsTip: showsEpisodeTip
                    )
                }

                // Required by TMDB's terms of use wherever their data is shown.
                Text("This product uses the TMDB API but is not endorsed or certified by TMDB.")
                    .font(.caption2)
                    .foregroundStyle(Color.textSecondary)
            }
            .listRowSeparator(.hidden)
            .listRowInsets(EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16))
            .listRowBackground(Color.clear)
        }
        .listStyle(.plain)
        .screenBackground()
        .environment(\.defaultMinListRowHeight, 0)
        // On the whole list rather than on a button: an episode marked deep
        // in a season, by tap or swipe, is felt even when the progress button
        // at the top has scrolled away. With the tap rather than with the
        // server's answer (#414); unmarking is quiet.
        .sensoryFeedback(.success, trigger: model.marksMade)
        .readableWidth()
        // An inset rather than an overlay, so the last rows can still be
        // scrolled clear of it.
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if let offer = model.catchUpOffer {
                CatchUpBanner(
                    offer: offer,
                    accept: { Task { await model.acceptCatchUp() } },
                    dismiss: { model.catchUpOffer = nil }
                )
                .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? .easeInOut(duration: 0.2) : .snappy, value: model.catchUpOffer)
        .navigationTitle(title.primaryTitle)
    }

    private func libraryEntry(title: TitleResponse, model: TitleDetailModel) -> some View {
        LibraryEntryView(
            title: title,
            adding: model.adding,
            episodesLeft: model.episodesLeft,
            add: { Task { await model.addToLibrary(title) } },
            setStatus: { itemId, status in
                Task { await model.setStatus(itemId: itemId, status: status) }
            },
            setRating: { itemId, rating in
                Task { await model.setRating(itemId: itemId, rating: rating) }
            },
            remove: { itemId in Task { await model.removeFromLibrary(itemId: itemId) } }
        )
        // What a ScrollView gives a button with no style of its own. In a List
        // the default turns the whole row into the button's tap target, which
        // a row holding several controls cannot have. Not set on the List
        // itself: swipe action buttons would take it too, and then never
        // appear.
        .buttonStyle(.borderless)
    }
}

/// A cinematic header: the backdrop (or the blurred poster when there is
/// none) across the top, the poster centred over its faded lower edge, and
/// the title, year, runtime and ratings centred under it on the plain screen.
///
/// Only the poster sits on the artwork. Text on a backdrop is only as legible
/// as the image behind it allows, and with a large text size or a long title
/// it would climb into the part the fade does not cover.
private struct TitleHeader: View {
    let title: TitleResponse

    var body: some View {
        VStack(spacing: 0) {
            BackdropView(
                url: title.backdropUrl.flatMap(URL.init(string:)),
                fallbackURL: title.posterUrl.flatMap(URL.init(string:))
            )
            PosterView(
                url: title.posterUrl.flatMap(URL.init(string:)),
                title: title.primaryTitle
            )
            .frame(width: 140)
            .shadow(color: .black.opacity(0.35), radius: 18, y: 10)
            // Up over the backdrop's faded edge. Negative padding rather
            // than an offset, so the space it leaves is taken back too.
            .padding(.top, -150)

            VStack(spacing: 6) {
                Text(title.primaryTitle)
                    .font(.title.bold())
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)

                if let facts = facts {
                    Text(facts)
                        .font(.subheadline)
                        .foregroundStyle(Color.textSecondary)
                        .multilineTextAlignment(.center)
                }

                // Two rating sources, always labelled so they cannot be
                // confused, and each omitted entirely when absent rather
                // than rendered as 0.0.
                let ratings = ratingLabels
                if !ratings.isEmpty {
                    // Side by side, or one above the other when large text
                    // would squeeze them.
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 8) { chips(ratings) }
                        VStack(spacing: 8) { chips(ratings) }
                    }
                    .padding(.top, 6)
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 14)
        }
        .frame(maxWidth: .infinity)
    }

    private func chips(_ labels: [String]) -> some View {
        ForEach(labels, id: \.self) { label in
            Text(label)
                .font(.footnote.weight(.bold))
                .fixedSize()
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(.quaternary, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
    }

    /// "2024 · 44 min", from whichever of the two are known.
    private var facts: String? {
        var parts: [String] = []
        if let date = title.releaseDate {
            parts.append(date.formatted(.dateTime.year()))
        }
        if let runtime = title.runtimeMinutes {
            parts.append(String(localized: "\(runtime) min"))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var ratingLabels: [String] {
        var labels: [String] = []
        if let tmdb = title.providerRating {
            labels.append(String(localized: "TMDB \(tmdb.formatted(.number.precision(.fractionLength(1))))"))
        }
        if let imdb = title.imdbRating {
            labels.append(String(localized: "IMDb \(imdb.formatted(.number.precision(.fractionLength(1))))"))
        }
        return labels
    }
}

/// Where the user is, and the single action that moves them forward.
///
/// The whole product is judged on this button, so it is full width, names
/// the episode it records and sits straight under the header: people press it
/// repeatedly, on a sofa, one-handed. The bell beside it is the new-episode
/// switch, which used to be a row of its own further down.
private struct EpisodeProgressView: View {
    let progress: TitleProgress
    let isMarking: Bool
    /// Nil: no bell, because the setting could not be read.
    let notifying: Bool?
    let markNext: () -> Void
    let setNotifying: (Bool) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                if let code = progress.nextEpisodeCode {
                    Button(action: markNext) {
                        // A check, not a play symbol: this records the
                        // episode, it does not play it, and play is the
                        // WATCHING status's.
                        Label("Mark \(EpisodePlace.short(code)) watched", systemImage: "checkmark.circle")
                            .font(.headline)
                            .frame(maxWidth: .infinity, minHeight: 34)
                            // Read short, heard in full (#347).
                            .accessibilityLabel(Text("Mark \(EpisodePlace.spoken(code)) watched"))
                    }
                    .prominentAction()
                    .controlSize(.large)
                    .disabled(isMarking)
                } else {
                    // Caught up is a real state and deserves saying, not a gap.
                    Label("You're all caught up.", systemImage: "checkmark.circle.fill")
                        .font(.headline)
                        .foregroundStyle(Color.textSecondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                if let notifying {
                    Button {
                        setNotifying(!notifying)
                    } label: {
                        Image(systemName: notifying ? "bell.fill" : "bell")
                            .contentTransition(.symbolEffect(.replace))
                            // The change lands after a request, outside any
                            // transaction; this makes the swap animate.
                            .animation(.default, value: notifying)
                            .font(.title3)
                            .frame(width: 50, height: 50)
                            // On is told apart by more than the glyph: the
                            // tile takes the accent's tint.
                            .background(
                                notifying ? AnyShapeStyle(Color.accentColor.opacity(0.22)) : AnyShapeStyle(.quaternary),
                                in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                            )
                    }
                    .accessibilityLabel("Notify me about new episodes")
                    .accessibilityValue(notifying ? Text("On") : Text("Off"))
                    .accessibilityAddTraits(.isToggle)
                }
            }

            HStack(spacing: 10) {
                ProgressView(value: Double(progress.percentComplete), total: 100)
                    .frame(minWidth: 80)
                    .accessibilityLabel(
                        "\(progress.watchedEpisodes) of \(progress.airedEpisodes) episodes watched"
                    )
                Text("\(progress.watchedEpisodes) of \(progress.airedEpisodes) episodes")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Color.textSecondary)
                    .monospacedDigit()
                    .accessibilityHidden(true)
            }

            if progress.nextEpisodeCode != nil, let name = progress.nextEpisodeName {
                Text("Next: \(name)")
                    .font(.subheadline)
                    .foregroundStyle(Color.textSecondary)
            }
        }
    }
}

/// What the Recommend sheet is for.
private struct RecommendTarget: Identifiable {
    let id = UUID()
    let name: String
}

/// Which episode's details are showing; Identifiable for `.sheet(item:)`.
private struct EpisodeRoute: Identifiable, Hashable {
    let snapshot: EpisodeResponse
    var id: Int64 { snapshot.id }
}
