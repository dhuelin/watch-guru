import SwiftUI
import WatchGuruAPI

/// A season, collapsed to a header until opened.
///
/// Long-running series have twenty seasons; rendering every episode of every
/// one at once is both slow and unreadable.
///
/// Meant for a List: the header, each episode and the closing divider are
/// separate rows, so each episode can have swipe actions of its own.
struct SeasonSection: View {
    let season: SeasonResponse
    let isExpanded: Bool
    let isMarking: Bool
    let toggle: () -> Void
    let markWatched: (EpisodeResponse) -> Void
    let markUpTo: (EpisodeResponse) -> Void
    let markSeason: () -> Void
    let openEpisode: (EpisodeResponse) -> Void

    var body: some View {
        // A Section, so the List lays out the header, each episode and the
        // divider as rows of their own.
        Section {
            HStack(spacing: 0) {
                Button(action: toggle) {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(title).font(.headline)
                            Text(subtitle)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                            .foregroundStyle(.secondary)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .padding(.vertical, 10)
                .accessibilityLabel(isExpanded ? Text("Collapse \(title)") : Text("Expand \(title)"))

                // A menu rather than a bare button: marking a whole season is
                // too big to sit one stray tap away, and a menu leaves room for
                // more season actions later.
                if canMarkSeason {
                    Menu {
                        Button(action: markSeason) {
                            Label("Mark season watched", systemImage: "checkmark.circle")
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                            .frame(width: 44, height: 44)
                    }
                    .menuStyle(.button)
                    .buttonStyle(.borderless)
                    .disabled(isMarking)
                    .accessibilityLabel(Text("Actions for \(title)"))
                }
            }
            .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 8))

            if isExpanded {
                ForEach(season.episodes, id: \.id) { episode in
                    EpisodeRow(episode: episode, isMarking: isMarking) {
                        markWatched(episode)
                    } markUpTo: {
                        markUpTo(episode)
                    } open: {
                        openEpisode(episode)
                    }
                    .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                }
            }

            // In a VStack: a List row lays out horizontally, and a bare
            // Divider there is drawn as a vertical rule.
            VStack { Divider() }
                .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
        }
    }

    private var canMarkSeason: Bool { TitleDetailModel.canMarkSeason(season) }

    private var title: String {
        if season.seasonNumber == 0 { return String(localized: "Specials") }
        // The provider's own season name where it has one; it arrives in
        // whatever language the catalogue was requested in.
        return season.name ?? String(localized: "Season \(season.seasonNumber)")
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

/// One episode.
///
/// The watched control is the highest-traffic thing in the app, so it gets a
/// 44pt target and an accessibility label naming the episode rather than
/// announcing "button".
private struct EpisodeRow: View {
    let episode: EpisodeResponse
    let isMarking: Bool
    let markWatched: () -> Void
    let markUpTo: () -> Void
    let open: () -> Void

    var body: some View {
        HStack(spacing: 8) {
            Button(action: markWatched) {
                Image(systemName: episode.watched ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(episode.watched ? Color.accentColor : Color.secondary)
                    .frame(width: 44, height: 44)
            }
            .buttonStyle(.plain)
            // An unaired episode cannot be watched, so the control is disabled
            // rather than offering an action the server would reject. A watched
            // one now toggles back, which is the common correction.
            .disabled(!episode.aired || isMarking)
            .accessibilityLabel(
                episode.watched
                    ? Text("Mark \(episode.code) unwatched")
                    : Text("Mark \(episode.code) watched")
            )

            // The rest of the row opens the episode: its plot, still and
            // air date have nowhere else to go.
            Button(action: open) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(label)
                            .font(.subheadline)
                            .lineLimit(1)
                            .foregroundStyle(episode.aired ? .primary : .secondary)

                        if !episode.aired {
                            // A String built here, so it is looked up here: Text(String)
                            // would show it verbatim, in English, in every language.
                            Text(episode.airDate.map { String(localized: "Airs \($0.formatted(.dateTime.day().month().year()))") }
                                 ?? String(localized: "Not yet aired"))
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        } else if episode.watchCount > 1 {
                            Text("Watched \(episode.watchCount) times")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint(Text("Shows the episode's details"))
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
            if episode.aired && !isMarking {
                Button(action: markWatched) {
                    if episode.watched {
                        Label("Mark unwatched", systemImage: "circle")
                    } else {
                        Label("Mark watched", systemImage: "checkmark.circle")
                    }
                }
                .tint(episode.watched ? .gray : .accentColor)

                Button(action: markUpTo) {
                    Label("Mark all up to here", systemImage: "checkmark.circle.badge.checkmark")
                }
                // Grey rather than another violet: beside "Mark watched" the
                // two read as one colour, and this one marks a whole run.
                .tint(.gray)
            }
        }
    }

    private var label: String {
        if let name = episode.name { return "\(episode.code) · \(name)" }
        return episode.code
    }
}

/// The offer, after an episode is ticked, to mark the unwatched ones before it.
///
/// A banner rather than an alert: someone who skipped a recap on purpose
/// should be able to ignore it, and it goes away on its own. Not while
/// VoiceOver is on, though, where reaching it can take longer than that.
struct CatchUpBanner: View {
    let offer: TitleDetailModel.CatchUpOffer
    let isMarking: Bool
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
            Text(message)
                .font(.subheadline)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)

            HStack(spacing: 4) {
                Button("Mark", action: accept)
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .disabled(isMarking)

                Button(action: dismiss) {
                    Image(systemName: "xmark")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("Close"))
            }
        }
        .padding(.leading, 16)
        .padding(.vertical, 4)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .shadow(color: .black.opacity(0.15), radius: 10, y: 4)
        // A phone's width on iPad, not a strip across the whole screen.
        .frame(maxWidth: 560)
        .padding(.horizontal, 16)
        .padding(.bottom, 8)
        // Restarts for each new offer, and when VoiceOver is switched, so
        // ticking another episode gives the new question its full time.
        .task(id: TimerKey(offer: offer, voiceOver: voiceOver)) {
            // Said aloud, since VoiceOver would otherwise never find it.
            if voiceOver { AccessibilityNotification.Announcement(message).post() }
            guard !voiceOver else { return }
            try? await Task.sleep(for: .seconds(8))
            if !Task.isCancelled { dismiss() }
        }
    }

    private struct TimerKey: Equatable {
        let offer: TitleDetailModel.CatchUpOffer
        let voiceOver: Bool
    }

    private var message: String {
        offer.earlier == 1
            ? String(localized: "Also mark the episode before \(offer.episode.code)?")
            : String(localized: "Also mark the \(offer.earlier) episodes before \(offer.episode.code)?")
    }
}
