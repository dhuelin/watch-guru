import SwiftUI
import WatchGuruAPI

/// The full-screen taste setup: a welcome, quick picks, the swipe deck and a
/// summary (#120).
///
/// Shown once after the first sign-in, and from Profile ("Tune your taste")
/// whenever somebody wants to sharpen it. Seen and want swipes land in the
/// library at once, so the app is already full when this closes.
struct TasteSetupView: View {

    enum Step { case welcome, picks, deck, summary }

    let firstStep: Step
    let onClose: () -> Void

    @Environment(Session.self) private var session
    @State private var model: TasteSetupModel?
    @State private var step: Step

    init(firstStep: Step = .welcome, onClose: @escaping () -> Void) {
        self.firstStep = firstStep
        self.onClose = onClose
        _step = State(initialValue: firstStep)
    }

    var body: some View {
        Group {
            if let model {
                switch step {
                case .welcome:
                    TasteWelcomeStep(model: model, next: { go(.picks) }, skip: { close(skipped: true) })
                case .picks:
                    // From Profile the picks are the first step, so their
                    // corner button closes the setup instead of going back.
                    TastePicksStep(model: model, closes: firstStep != .welcome,
                                   back: { if firstStep == .welcome { go(.welcome) } else { close(skipped: false) } }) {
                        Task { await model.savePicks() }
                        go(.deck)
                    }
                case .deck:
                    TasteDeckStep(model: model) {
                        Task {
                            await model.drain()
                            session.watchRevision += 1
                            await model.finish()
                        }
                        go(.summary)
                    }
                case .summary:
                    TasteSummaryStep(model: model, firstTime: firstStep == .welcome, keepSwiping: { go(.deck) }) {
                        close(skipped: false)
                    }
                }
            } else {
                ProgressView()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.screenBackground)
        .task {
            if model == nil {
                let created = TasteSetupModel(client: session.client)
                created.onLibraryChanged = { [session] in session.watchRevision += 1 }
                model = created
                UsageAnalytics.logOnceConsented(.tasteSetupStarted)
                await created.start()
            }
        }
    }

    private func go(_ next: Step) {
        withAnimation(.easeInOut(duration: 0.25)) { step = next }
    }

    /// Closes at once. The last swipes and "finished" reach the server
    /// afterwards: waiting for them first left the screen stuck on a slow or
    /// failing connection, with no other way out (#216).
    private func close(skipped: Bool) {
        UsageAnalytics.logOnceConsented(skipped ? .tasteSetupSkipped : .tasteSetupFinished)
        onClose()
        guard let model else { return }
        session.libraryFilling = true
        Task { [session] in
            // Not for long: without a connection every answer takes its three
            // tries, and Home would be a skeleton with nothing to press.
            let patience = Task {
                try await Task.sleep(for: .seconds(5))
                await Self.reloadHome(session)
            }
            await model.drain()
            patience.cancel()
            await Self.reloadHome(session)
            await model.finish()
        }
    }

    private static func reloadHome(_ session: Session) async {
        // Home lists what is in the library; the deck just changed it.
        session.watchRevision += 1
        // Lets Home start, so that it goes from waiting to loading.
        await Task.yield()
        session.libraryFilling = false
    }
}

// MARK: - Welcome

private struct TasteWelcomeStep: View {

    let model: TasteSetupModel
    let next: () -> Void
    let skip: () -> Void
    @State private var bringingHistory = false
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Spacer()
                Button("Skip setup", action: skip)
                    .foregroundStyle(Color.textSecondary)
                    .frame(minWidth: 44, minHeight: 44)
            }

            // Scrolls at large text sizes, so "Get started" is never pushed
            // off the screen.
            ScrollView {
            VStack(alignment: .leading, spacing: 0) {
            // Decoration: at the accessibility sizes it would push the
            // headline off the screen.
            if !typeSize.isAccessibilitySize {
                fan
                    .frame(maxWidth: .infinity)
                    .frame(height: 300)
                    .padding(.top, 8)
                    .accessibilityHidden(true)
            }

            Text("Let's learn your taste")
                .font(.largeTitle.bold())
                .padding(.top, 24)
            Text("Swipe through a few series and films. Watch Guru fills your library and gets better at suggesting what to watch next.")
                .font(.body)
                .foregroundStyle(Color.textSecondary)
                .padding(.top, 8)

            HStack(spacing: 8) {
                // Physical directions on purpose: the swipe is to the right
                // whatever the language, so these arrows must not mirror.
                GestureHint(systemImage: "arrow.right", tint: .positive, text: "Watched") // a11y: physical
                GestureHint(systemImage: "arrow.up", tint: .accentColor, text: "Watchlist")
                GestureHint(systemImage: "arrow.left", tint: .caution, text: "Not interested") // a11y: physical
            }
            .padding(.top, 20)
            // With the words, not under them, where three lines each would
            // leave the words no room.
            if typeSize.isAccessibilitySize { secondary }
            }
            }
            .scrollBounceBehavior(.basedOnSize)

            Button(action: next) {
                Text("Get started").frame(maxWidth: .infinity)
            }
            .prominentAction()
            .controlSize(.large)
            .buttonBorderShape(.capsule)
            .padding(.top, 12)
            if !typeSize.isAccessibilitySize { secondary }
        }
        .sheet(isPresented: $bringingHistory) {
            BringHistoryView()
        }
        .padding(.horizontal, 24)
        .padding(.bottom, 16)
        .frame(maxWidth: 560)
    }

    /// Somebody switching apps (#254) brings their history first, so the deck
    /// does not ask about titles they already logged. Right under the primary
    /// action, as the secondary choice, not fine print.
    @ViewBuilder
    private var secondary: some View {
        Button {
            bringingHistory = true
        } label: {
            Text("Coming from TV Time, Trakt or Letterboxd?")
                .font(.subheadline.weight(.semibold))
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity, minHeight: 44)
                .contentShape(.rect)
        }
        .padding(.top, 4)
        Text("Takes about two minutes. You can do it again in Profile.")
            .font(.footnote)
            .foregroundStyle(Color.textSecondary)
            .frame(maxWidth: .infinity)
            .multilineTextAlignment(.center)
            .padding(.top, 4)
    }

    /// The first three cards of the deck, fanned out: the deck is loading
    /// while this screen is read.
    private var fan: some View {
        let posters = model.cards.prefix(3).map { $0.posterUrl.flatMap(URL.init(string:)) }
        return ZStack {
            fanCard(posters.count > 1 ? posters[1] : nil, title: model.cards.dropFirst().first?.title ?? "")
                .rotationEffect(.degrees(-10))
                .offset(x: -80, y: 20)
            fanCard(posters.count > 2 ? posters[2] : nil, title: model.cards.dropFirst(2).first?.title ?? "")
                .rotationEffect(.degrees(10))
                .offset(x: 80, y: 20)
            fanCard(posters.first ?? nil, title: model.cards.first?.title ?? "")
                .scaleEffect(1.15)
        }
    }

    private func fanCard(_ url: URL?, title: String) -> some View {
        PosterView(url: url, title: title)
            .frame(width: 150)
            .shadow(color: .black.opacity(0.35), radius: 12, y: 8)
    }
}

private struct GestureHint: View {
    let systemImage: String
    let tint: Color
    let text: LocalizedStringKey

    var body: some View {
        VStack(spacing: 6) {
            Image(systemName: systemImage)
                .font(.title3.weight(.semibold))
                .foregroundStyle(tint)
            Text(text)
                .font(.footnote.weight(.semibold))
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, 6)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 14))
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Quick picks

private struct TastePicksStep: View {

    @Bindable var model: TasteSetupModel
    /// The corner button closes the setup rather than going back a step.
    let closes: Bool
    let back: () -> Void
    let next: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Button(action: back) {
                    Image(systemName: closes ? "xmark" : "chevron.backward")
                        .font(.title3.weight(.semibold))
                        .frame(minWidth: 44, minHeight: 44)
                }
                .accessibilityLabel(closes ? Text("Close") : Text("Back"))
                Spacer()
                Button("No preference", action: next)
                    .foregroundStyle(Color.textSecondary)
                    .frame(minHeight: 44)
            }
            .frame(minHeight: 44)

            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Text("What do you watch?")
                        .font(.title.bold())
                        .padding(.top, 8)
                    Text("A head start for your first cards. Optional.")
                        .foregroundStyle(Color.textSecondary)
                        .padding(.top, 6)

                    Picker("Series or films", selection: $model.kinds) {
                        Text("Series").tag(TastePreferences.Kinds.series)
                        Text("Films").tag(TastePreferences.Kinds.movies)
                        Text("Both").tag(TastePreferences.Kinds.both)
                    }
                    .pickerStyle(.segmented)
                    .padding(.top, 20)

                    Text("Genres you like")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Color.textSecondary)
                        .textCase(.uppercase)
                        .padding(.top, 26)

                    ChipFlow(spacing: 8) {
                        ForEach(TasteGenreName.all, id: \.self) { key in
                            chip(key)
                        }
                    }
                    .padding(.top, 12)
                }
            }

            Button(action: next) {
                Text("Start swiping").frame(maxWidth: .infinity)
            }
            .prominentAction()
            .controlSize(.large)
            .buttonBorderShape(.capsule)
            .padding(.top, 12)
        }
        .padding(.horizontal, 24)
        .padding(.bottom, 16)
        .frame(maxWidth: 560)
    }

    private func chip(_ key: String) -> some View {
        let genre = TastePreferences.Genres(rawValue: key)
        let on = genre.map { model.genres.contains($0) } ?? false
        return Button {
            guard let genre else { return }
            if on { model.genres.remove(genre) } else { model.genres.insert(genre) }
        } label: {
            Text(verbatim: TasteGenreName.label(key))
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 16)
                .frame(minHeight: 44)
                .foregroundStyle(on ? Color.onAccent : Color.primary)
                .background(on ? Color.accentColor : Color.clear, in: Capsule())
                .overlay(Capsule().strokeBorder(on ? Color.accentColor : Color.controlOutline))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// Lays chips out in rows, wrapping like text.
struct ChipFlow: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, row: CGFloat = 0, widest: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x > 0, x + size.width > width {
                y += row + spacing
                x = 0
                row = 0
            }
            x += size.width + spacing
            widest = max(widest, x - spacing)
            row = max(row, size.height)
        }
        return CGSize(width: proposal.width ?? widest, height: y + row)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, row: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x > bounds.minX, x + size.width > bounds.maxX {
                y += row + spacing
                x = bounds.minX
                row = 0
            }
            view.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
            x += size.width + spacing
            row = max(row, size.height)
        }
    }
}

// MARK: - Summary

private struct TasteSummaryStep: View {

    let model: TasteSetupModel
    /// After the first sign-in rather than from Profile.
    let firstTime: Bool
    let keepSwiping: () -> Void
    let done: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize
    /// Grows with the text under it, as the cast's photos do.
    @ScaledMetric(relativeTo: .footnote) private var scaledPoster: CGFloat = 96

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Image(systemName: "checkmark")
                        .font(.title.weight(.bold))
                        .foregroundStyle(Color.accentColor)
                        .frame(width: 64, height: 64)
                        .background(Color.accentColor.opacity(0.15), in: Circle())
                        .padding(.top, 40)
                        .accessibilityHidden(true)
                    (firstTime ? Text("Your library is ready") : Text("Your taste is updated"))
                        .font(.largeTitle.bold())
                        .padding(.top, 20)
                    if let line = tasteLine {
                        Text(verbatim: line)
                            .foregroundStyle(Color.textSecondary)
                            .padding(.top, 8)
                    }

                    stillWatching
                    // A tick above may be one of them.
                    if model.unsaved > 0 {
                        TasteUnsavedLine().padding(.top, 12)
                    }

                    if let profile = model.profile {
                        Text("So far")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(Color.textSecondary)
                            .textCase(.uppercase)
                            .padding(.top, 24)
                        HStack(spacing: 10) {
                            CountTile(count: profile.seen, label: "Watched", tint: .positive)
                            CountTile(count: profile.want, label: "Watchlist", tint: .accentColor)
                            CountTile(count: profile.notInterested, label: "Not interested", tint: .caution)
                        }
                        .padding(.top, 10)

                        if !profile.topGenres.isEmpty {
                            Text("Your top genres")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(Color.textSecondary)
                                .textCase(.uppercase)
                                .padding(.top, 26)
                            VStack(spacing: 10) {
                                ForEach(profile.topGenres.prefix(4), id: \.genre) { share in
                                    GenreBar(name: TasteGenreName.label(share.genre.rawValue),
                                             share: share.share / (profile.topGenres.first?.share ?? 1))
                                }
                            }
                            .padding(.top, 12)
                        }
                    }

                    Label {
                        Text("Sharpen it any time in Profile, under Tune your taste. Titles you passed on can come back later, and Search always shows everything.")
                            .font(.subheadline)
                            .foregroundStyle(Color.textSecondary)
                    } icon: {
                        Image(systemName: "sparkles").foregroundStyle(Color.accentColor)
                    }
                    .padding(16)
                    .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 16))
                    .padding(.top, 26)
                }
                // Inside the scroll view, so the posters can run to its edge.
                .padding(.horizontal, Self.margin)
            }

            Group {
            Button(action: done) {
                (firstTime ? Text("Go to Up Next") : Text("Done")).frame(maxWidth: .infinity)
            }
            .prominentAction()
            .controlSize(.large)
            .buttonBorderShape(.capsule)
            .padding(.top, 12)
            Button("Keep swiping", action: keepSwiping)
                .frame(maxWidth: .infinity, minHeight: 44)
                .padding(.top, 4)
            }
            .padding(.horizontal, Self.margin)
        }
        .padding(.bottom, 16)
        .frame(maxWidth: 560)
    }

    private static let margin: CGFloat = 24

    /// The series marked as watched, to pick the ones still being watched
    /// (#416): those go to Up Next, which would otherwise be empty after the
    /// setup.
    @ViewBuilder
    private var stillWatching: some View {
        let series = model.history.filter(\.isWatchedSeries)
        if !series.isEmpty {
            Text("Still watching any of these?")
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
                .padding(.top, 26)
            Text("Tap the ones you're in the middle of and they go to Up Next. Open one there to mark how far you are.")
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
                .padding(.top, 4)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) {
                    ForEach(series) { swiped in
                        Button {
                            model.setStillWatching(swiped.id, !swiped.stillWatching)
                        } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                PosterView(url: swiped.card.posterUrl.flatMap(URL.init(string:)),
                                           title: swiped.card.title)
                                    .overlay(alignment: .topTrailing) {
                                        SelectionMark(isSelected: swiped.stillWatching, onArtwork: true)
                                            .padding(6)
                                    }
                                    .accessibilityHidden(true)
                                Text(verbatim: swiped.card.title)
                                    .font(.footnote.weight(.semibold))
                                    .foregroundStyle(.primary)
                                    // Room for all its lines in every one: the row is as
                                    // high as its first, and squeezed the poster of a
                                    // title that needed more.
                                    .lineLimit(typeSize.isAccessibilitySize ? 4 : 2, reservesSpace: true)
                                    .multilineTextAlignment(.leading)
                            }
                            .frame(width: min(scaledPoster, 144))
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(swiped.stillWatching ? .isSelected : [])
                        .sensoryFeedback(.selection, trigger: swiped.stillWatching)
                    }
                }
            }
            // To the screen's edge, starting in line with the text.
            .contentMargins(.horizontal, Self.margin, for: .scrollContent)
            .padding(.horizontal, -Self.margin)
            .padding(.top, 12)
        }
    }

    /// "You like crime, sci-fi and comedy."
    private var tasteLine: String? {
        let names = (model.profile?.topGenres ?? []).prefix(3).map { TasteGenreName.label($0.genre.rawValue) }
        guard !names.isEmpty else { return nil }
        let list = names.formatted(.list(type: .and))
        return String(localized: "You like \(list).")
    }
}

/// Some answers did not reach the server, also after trying again.
struct TasteUnsavedLine: View {
    var body: some View {
        Label("Some answers could not be saved. Check your connection.", systemImage: "wifi.exclamationmark")
            .font(.footnote)
            .foregroundStyle(Color.caution)
    }
}

private struct CountTile: View {
    let count: Int
    let label: LocalizedStringKey
    let tint: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(count, format: .number)
                .font(.title.bold())
                .foregroundStyle(tint)
            Text(label)
                .font(.footnote)
                .foregroundStyle(Color.textSecondary)
                .lineLimit(2)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .combine)
    }
}

private struct GenreBar: View {
    let name: String
    let share: Double

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // Above the bar at the accessibility sizes, where a genre's name does
        // not fit a column beside it.
        let large = typeSize.isAccessibilitySize
        let layout = large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(spacing: 12))
        layout {
            Text(verbatim: name)
                .font(.subheadline.weight(.semibold))
                .frame(width: large ? nil : 110, alignment: .leading)
            GeometryReader { proxy in
                ZStack(alignment: .leading) {
                    Capsule().fill(.quaternary)
                    Capsule().fill(Color.accentColor)
                        .frame(width: proxy.size.width * max(0.05, min(1, share)))
                }
            }
            .frame(height: 8)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: name))
    }
}
