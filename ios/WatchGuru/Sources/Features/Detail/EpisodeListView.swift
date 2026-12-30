import SwiftUI
import TipKit
import WatchGuruAPI

/// The episode list of a series: a row of season chips, the chosen season's
/// count with its "Mark season watched" button, then that season's episodes.
///
/// One season at a time: long-running series have twenty, and rendering every
/// episode of every one at once is both slow and unreadable. Chips rather than
/// collapsible headers, so moving between seasons is one tap and the list
/// never closes on someone.
///
/// Meant for a List: the chips, the summary and each episode are rows of
/// their own, so each episode can have swipe actions.
struct SeasonEpisodes: View {
    let seasons: [SeasonResponse]
    let selected: Int?
    /// The episode the big button would mark, for its badge here.
    let nextEpisodeId: Int64?
    let fallbackStillURL: URL?
    let select: (Int) -> Void
    let markWatched: (EpisodeResponse) -> Void
    let markUpTo: (EpisodeResponse) -> Void
    let markSeason: (SeasonResponse) -> Void
    let unmarkSeason: (SeasonResponse) -> Void
    let openEpisode: (EpisodeResponse) -> Void
    /// Whether the one-time tip about swiping and holding an episode shows
    /// above the episodes (#336).
    var showsTip = false

    @State private var centredChips = false

    var body: some View {
        let ordered = Self.ordered(seasons)
        let season = ordered.first { $0.seasonNumber == selected } ?? ordered.first

        Group {
            // A single season needs no picker.
            if ordered.count > 1 {
                ScrollViewReader { proxy in
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(ordered, id: \.seasonNumber) { item in
                                FilterChip(
                                    title: Text(verbatim: Self.title(of: item)),
                                    isSelected: item.seasonNumber == season?.seasonNumber,
                                    systemImage: Self.isFinished(item) ? "checkmark" : nil
                                ) {
                                    select(item.seasonNumber)
                                }
                                .accessibilityValue(Self.isFinished(item) ? Text("Watched") : Text(verbatim: ""))
                                .id(item.seasonNumber)
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                    // The season holding the next episode can be the twelfth:
                    // bring the chosen chip into view, once. List rows appear
                    // again on every scroll back, and that must not undo
                    // where someone has since moved the chips.
                    .task {
                        guard !centredChips, let number = season?.seasonNumber else { return }
                        centredChips = true
                        proxy.scrollTo(number, anchor: .center)
                    }
                }
                .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 0))
            }

            if let season {
                SeasonSummary(season: season) { markSeason(season) } unmarkSeason: { unmarkSeason(season) }
                    .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))

                // Only above a season with an episode the gestures work on.
                if showsTip && season.episodes.contains(where: \.aired) {
                    TipView(EpisodeGesturesTip())
                        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
                        .onAppear { GestureTips.shown(.episodes) }
                }

                ForEach(season.episodes, id: \.id) { episode in
                    EpisodeRow(
                        episode: episode,
                        isNext: episode.id == nextEpisodeId,
                        fallbackStillURL: fallbackStillURL
                    ) {
                        markWatched(episode)
                    } markUpTo: {
                        markUpTo(episode)
                    } open: {
                        openEpisode(episode)
                    }
                    .listRowInsets(EdgeInsets(top: 2, leading: 12, bottom: 2, trailing: 12))
                }
            }
        }
        .listRowSeparator(.hidden)
        .listRowBackground(Color.clear)
    }

    /// The main run in order, then specials: season 0 comes first from the
    /// provider, but almost nobody starts a series there.
    nonisolated static func ordered(_ seasons: [SeasonResponse]) -> [SeasonResponse] {
        seasons.filter { $0.seasonNumber > 0 } + seasons.filter { $0.seasonNumber == 0 }
    }

    nonisolated static func title(of season: SeasonResponse) -> String {
        if season.seasonNumber == 0 { return String(localized: "Specials") }
        // "Season 2" rather than the provider's season name: a chip has room
        // for a few words, and names like "The Final Chapter" lose the order.
        return String(localized: "Season \(season.seasonNumber)")
    }

    /// Every aired episode watched, and at least one aired.
    nonisolated static func isFinished(_ season: SeasonResponse) -> Bool {
        season.airedEpisodes > 0 && season.watchedEpisodes >= season.airedEpisodes
    }
}

/// The chosen season's count, and the one action on a whole season: marking
/// what is left of it, or taking a finished one back (#415).
///
/// A button rather than a menu holding it: a menu with a single item is an
/// extra tap for nothing. It names what it does, so it is not mistaken for
/// the episode ticks.
private struct SeasonSummary: View {
    let season: SeasonResponse
    let markSeason: () -> Void
    let unmarkSeason: () -> Void

    @State private var confirmingUnmark = false

    var body: some View {
        // The button goes under the count when the two do not fit side by
        // side, in German or at a large text size.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) {
                count.lineLimit(1)
                Spacer(minLength: 0)
                action.lineLimit(1)
            }
            VStack(alignment: .leading, spacing: 0) {
                count
                action
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        // Here rather than on the button, which moves when the text grows.
        .confirmationDialog(
            unmarkQuestion, isPresented: $confirmingUnmark, titleVisibility: .visible
        ) {
            Button("Mark unwatched", role: .destructive, action: unmarkSeason)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The viewings go from your history, with your ratings and notes. This cannot be undone.")
        }
    }

    private var count: some View {
        Text(subtitle)
            .font(.subheadline)
            .foregroundStyle(Color.textSecondary)
    }

    @ViewBuilder private var action: some View {
        if TitleDetailModel.canMarkSeason(season) {
            Button(action: markSeason) {
                Label("Mark season watched", systemImage: "checkmark.circle")
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
            }
            .buttonStyle(.borderless)
        } else if season.episodes.contains(where: \.watched) {
            // Quieter than the mark: it is there for the day it is needed.
            Button { confirmingUnmark = true } label: {
                Text("Mark season unwatched")
                    .font(.subheadline)
                    .frame(minHeight: 44)
            }
            .buttonStyle(.borderless)
            .tint(Color.textSecondary)
        }
    }

    private var unmarkQuestion: String {
        let count = season.episodes.filter(\.watched).count
        return season.seasonNumber == 0
            ? String(localized: "Mark \(count) specials unwatched?")
            : String(localized: "Mark \(count) episodes of season \(season.seasonNumber) unwatched?")
    }

    private var subtitle: String {
        let counts = String(
            localized: "\(season.watchedEpisodes) of \(season.airedEpisodes) watched")
        // Specials are shown but excluded from series progress; saying so keeps
        // the numbers from looking wrong.
        //
        // One key for the whole line rather than a suffix concatenated on: a
        // translation needs to be able to put the clause where its language
        // wants it, and half a sentence cannot be moved.
        return season.seasonNumber == 0
            ? String(localized: "\(counts) · not counted towards progress")
            : counts
    }
}

/// One episode: its still, code and length, name, a status line, and the
/// watched control.
///
/// The watched control is the highest-traffic thing in the app, so it gets a
/// 44pt target and an accessibility label naming the episode rather than
/// announcing "button". The next episode is tinted and badged, so it can be
/// found in a long season at a glance.
private struct EpisodeRow: View {
    let episode: EpisodeResponse
    let isNext: Bool
    let fallbackStillURL: URL?
    let markWatched: () -> Void
    let markUpTo: () -> Void
    let open: () -> Void

    @ScaledMetric(relativeTo: .subheadline) private var stillWidth: CGFloat = 104
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: 12) {
            // The rest of the row opens the episode: its plot, still and air
            // date have nowhere else to go.
            Button(action: open) {
                HStack(spacing: 12) {
                    // At accessibility sizes the words need the width more
                    // than the picture does.
                    if !typeSize.isAccessibilitySize { still }
                    VStack(alignment: .leading, spacing: 2) {
                        // The badge lives on the still; without the still
                        // it moves here, so the next episode still says so.
                        if isNext && typeSize.isAccessibilitySize {
                            upNextBadge
                        }
                        Text(verbatim: caption(episode.place.short))
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(Color.textSecondary)
                            .accessibilityLabel(caption(episode.place.spoken))
                        Text(verbatim: episode.name ?? episode.place.short)
                            .font(.subheadline.weight(.semibold))
                            .lineLimit(2)
                            .foregroundStyle(episode.watched || !episode.aired ? Color.textSecondary : Color.primary)
                        if let status {
                            Text(verbatim: status)
                                .font(.caption)
                                .foregroundStyle(Color.textSecondary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint(Text("Shows the episode's details"))

            watchedControl
        }
        .padding(8)
        .background {
            if isNext {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(Color.accentColor.opacity(0.12))
            }
        }
        .contentShape(Rectangle())
        // Swipe rather than an overflow button: it is the gesture iOS users
        // already have, and it keeps the row uncluttered. A full swipe runs
        // the first action, the same toggle as the circle, so a run of
        // episodes can be ticked off without aiming at each one; a partial
        // swipe also offers marking everything up to here.
        //
        // From the trailing edge, as on Up Next: this screen is pushed, and
        // since iOS 26 a rightward swipe anywhere on a pushed screen goes
        // back, before a row's actions ever see it.
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            if episode.aired {
                Button {
                    Self.gestureUsed()
                    markWatched()
                } label: {
                    if episode.watched {
                        Label("Mark unwatched", systemImage: "circle")
                    } else {
                        Label("Mark watched", systemImage: "checkmark.circle")
                    }
                }
                .tint(episode.watched ? .gray : .accentColor)

                Button {
                    Self.gestureUsed()
                    markUpTo()
                } label: {
                    Label("Mark all up to here", systemImage: "checkmark.circle.badge.checkmark")
                }
                // Grey rather than another violet: beside "Mark watched" the
                // two read as one colour, and this one marks a whole run.
                .tint(.gray)
            }
        }
        // The same two in a long-press menu (#229): swipe actions are found
        // only by someone who was shown them.
        .contextMenu {
            if episode.aired {
                Button {
                    Self.gestureUsed()
                    markWatched()
                } label: {
                    if episode.watched {
                        Label("Mark unwatched", systemImage: "circle")
                    } else {
                        Label("Mark watched", systemImage: "checkmark.circle")
                    }
                }
                Button {
                    Self.gestureUsed()
                    markUpTo()
                } label: {
                    Label("Mark all up to here", systemImage: "checkmark.circle.badge.checkmark")
                }
            }
        }
    }

    /// A swipe or long-press action used: the tip about them is no longer
    /// needed, here or on any other series (#336).
    private static func gestureUsed() {
        EpisodeGesturesTip().invalidate(reason: .actionPerformed)
    }

    private var still: some View {
        StillView(
            url: episode.stillUrl.flatMap(URL.init(string:)),
            fallbackURL: fallbackStillURL,
            title: episode.name ?? episode.place.short
        )
        .frame(width: min(stillWidth, 160))
        .opacity(episode.watched ? 0.55 : 1)
        .overlay(alignment: .bottomLeading) {
            if isNext {
                upNextBadge.padding(5)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
    }

    private var upNextBadge: some View {
        Text("Up Next")
            .font(.caption2.weight(.heavy))
            .textCase(.uppercase)
            .lineLimit(1)
            .foregroundStyle(Color.onAccent)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(Color.accentColor, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
    }

    /// Changes only when the episode becomes watched, so the bounce
    /// celebrates finishing and not unticking.
    private var watchedBounce: Int { episode.watched ? episode.watchCount : 0 }

    /// Filled once watched; a strong ring on the next episode, a quieter
    /// one on the rest. An unaired episode cannot be watched, so the control is
    /// disabled rather than offering an action the server would reject. A
    /// watched one toggles back, which is the common correction.
    private var watchedControl: some View {
        Button(action: markWatched) {
            Image(systemName: "checkmark")
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(episode.watched ? Color.onAccent : (isNext ? Color.accentColor : Color.controlOutline))
                .frame(width: 44, height: 44)
                .background {
                    if episode.watched {
                        Circle().fill(Color.accentColor)
                    } else {
                        Circle().strokeBorder(
                            isNext ? Color.accentColor : Color.controlOutline,
                            lineWidth: isNext ? 2 : 1.5)
                    }
                }
                .contentShape(Circle())
                .contentShape(.hoverEffect, Circle())
                // A small bounce when it turns watched, as Reminders does
                // for a completed item (#234).
                .symbolEffect(.bounce, value: watchedBounce)
                .hoverEffect(.highlight)
        }
        .buttonStyle(.plain)
        .disabled(!episode.aired)
        .opacity(episode.aired ? 1 : 0.4)
        .accessibilityLabel(
            episode.watched
                ? Text("Mark \(episode.place.spoken) unwatched")
                : Text("Mark \(episode.place.spoken) watched")
        )
        // SwiftUI reads the checkmark symbol as "selected", ticked or not (#562).
        .accessibilityRemoveTraits(.isSelected)
    }

    /// "S2 E3 · 47 min", with the place read short or heard in full (#381).
    private func caption(_ place: String) -> String {
        guard let minutes = episode.runtimeMinutes, minutes > 0 else { return place }
        return [place, String(localized: "\(minutes) min")].joined(separator: " · ")
    }

    /// When it airs, or how often it was watched; nil when there is nothing
    /// to add. A String built here, so it is looked up here: Text(String)
    /// would show it verbatim, in English, in every language.
    private var status: String? {
        if !episode.aired {
            guard let airDate = episode.airDate else { return String(localized: "Not yet aired") }
            let day = Calendar.current.startOfDay(fromServer: airDate)
            return String(localized: "Airs \(day.formatted(.dateTime.day().month().year()))")
        }
        if episode.watchCount > 1 {
            return String(localized: "Watched \(episode.watchCount) times")
        }
        return nil
    }
}

/// The offer, after an episode is ticked, to mark the unwatched ones before it.
///
/// A banner rather than an alert: someone who skipped a recap on purpose
/// should be able to ignore it, and it goes away on its own. Not for someone
/// who may need longer to reach it, though (`staysUntilDismissed`).
struct CatchUpBanner: View {
    let offer: TitleDetailModel.CatchUpOffer
    let accept: () -> Void
    let dismiss: () -> Void

    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // Side by side until the text is large enough to be squeezed into a
        // sliver beside the buttons; then the buttons go underneath.
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 12))

        layout {
            Text(message(offer.episode.place.short))
                .font(.subheadline)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                // Read short, heard in full (#347).
                .accessibilityLabel(message(offer.episode.place.spoken))

            HStack(spacing: 4) {
                Button(action: accept) {
                    // 44 pt with the button's own padding.
                    Text("Mark").frame(minHeight: 30)
                }
                .prominentAction()

                Button(action: dismiss) {
                    Image(systemName: "xmark")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Color.textSecondary)
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Close"))
            }
        }
        .padding(.leading, 16)
        .padding(.vertical, 4)
        .floatingGlass(in: RoundedRectangle(cornerRadius: 16, style: .continuous), fallbackShadow: 10)
        // A phone's width on iPad, not a strip across the whole screen.
        .frame(maxWidth: 560)
        .padding(.horizontal, 16)
        .padding(.bottom, 8)
        // Restarts for each new offer, and when VoiceOver is switched, so
        // ticking another episode gives the new question its full time.
        .task(id: TimerKey(offer: offer, voiceOver: voiceOver)) {
            // Said aloud, since VoiceOver would otherwise never find it.
            if voiceOver { AccessibilityNotification.Announcement(message(offer.episode.place.spoken)).post() }
            guard !UndoCenter.staysUntilDismissed else { return }
            try? await Task.sleep(for: .seconds(8))
            if !Task.isCancelled { dismiss() }
        }
    }

    private struct TimerKey: Equatable {
        let offer: TitleDetailModel.CatchUpOffer
        let voiceOver: Bool
    }

    private func message(_ place: String) -> String {
        String(localized: "Also mark the \(offer.earlier) episodes before \(place)?")
    }
}
