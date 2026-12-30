import SwiftUI
import UIKit
import WatchGuruAPI

/// The sheet after "Mark … watched": the season or series it completed
/// (``MilestoneCard``), what was logged, the streak it kept
/// going, what the person thought of it (rating, mood, note), and the next
/// episode one tap away.
///
/// The moment after finishing an episode is when people have an opinion and
/// the next one queued, so both are offered here instead of somewhere further
/// down the title screen. Nothing on it is required: Done, or a swipe down,
/// leaves the log exactly as the button made it.
///
/// The review is of this episode, on this viewing. Rating and mood are saved
/// as they are picked; the note when it is submitted, and in any case when
/// the sheet closes or moves on to the next episode.
struct LogSheetView: View {
    let logged: TitleDetailModel.LoggedEpisode
    let isMarking: Bool
    @Binding var review: TitleDetailModel.LoggedEpisode.Review
    let save: () -> Void
    let markNext: () -> Void
    /// Done at a happy moment: the presenter asks for a rating after closing.
    var happyMoment: () -> Void = {}
    /// The title's poster, for the share card.
    var posterUrl: String?

    @FocusState private var noteFocused: Bool
    @State private var detent: PresentationDetent = .medium

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        // In a navigation container only so the keyboard's Done button shows;
        // the bar itself is hidden.
        NavigationStack {
            content
                .toolbar(.hidden, for: .navigationBar)
        }
        .presentationDetents([.medium, .large], selection: $detent)
        // A season or series takes room above the rating, which should not
        // need a scroll for it.
        .onChange(of: logged.milestone?.isShared ?? false, initial: true) { _, shared in
            if shared { detent = .large }
        }
        .presentationDragIndicator(.visible)
    }

    private var content: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                if let milestone = logged.milestone {
                    MilestoneCard(milestone: milestone, titleName: logged.titleName, posterUrl: posterUrl)
                }
                header
                if let streak = logged.streak, streak.current >= 2 {
                    StreakLine(streak: streak)
                        .transition(.opacity)
                }
                // A viewing still waiting for a network has nothing on the
                // server to attach a review to yet.
                if !logged.queued {
                    RatingBlock(rating: review.rating, isBusy: false) { rating in
                        review.rating = rating
                        save()
                    }
                    MoodChips(mood: review.mood) { mood in
                        review.mood = mood
                        save()
                    }
                    noteField
                    if logged.reviewFailed {
                        Label("Couldn't save your review. It will be tried again when you close this.", systemImage: "exclamationmark.triangle")
                            .font(.footnote)
                            .foregroundStyle(Color.textSecondary)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 20)
            .padding(.top, 28)
            .padding(.bottom, 12)
            .animation(.default, value: logged)
        }
        .scrollBounceBehavior(.basedOnSize)
        // A way out of the keyboard however the toolbar fares in a sheet.
        .scrollDismissesKeyboard(.interactively)
        .safeAreaInset(edge: .bottom) { actions }
    }

    private var noteField: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Note").font(.headline)
            TextField("What stayed with you? Only you see this.", text: $review.note, axis: .vertical)
                .lineLimit(3...6)
                .focused($noteFocused)
                // Return makes a new line in a field that grows, so Done
                // sits above the keyboard instead.
                .toolbar {
                    ToolbarItemGroup(placement: .keyboard) {
                        Spacer()
                        Button("Done") { noteFocused = false }
                    }
                }
                .onChange(of: review.note) { _, note in
                    let capped = TitleDetailModel.LoggedEpisode.Review.capped(note)
                    if capped != note { review.note = capped }
                }
                .onChange(of: noteFocused) { _, focused in
                    if !focused { save() }
                }
                .padding(12)
                .background(Color.cardBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: 12) {
            headerText
                .frame(maxWidth: .infinity, alignment: .leading)
            ShareCardLink(kind: .log, message: shareMessage, make: { [card = LogShareCard.Content(logged: logged, review: review), posterUrl] in
                await LogShareCard.png(card, posterUrl: posterUrl)
            }) {
                // Not only "Share": a season's card has a button of its own.
                Label("Share this viewing", systemImage: "square.and.arrow.up")
                    .labelStyle(.iconOnly)
                    .font(.title3)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
        }
    }

    private var shareMessage: String {
        let watched = logged.code.map { "\(logged.titleName) \(EpisodePlace.short($0))" } ?? logged.titleName
        return String(localized: "Just watched \(watched), tracked with Watch Guru.")
    }

    private var headerText: some View {
        VStack(alignment: .leading, spacing: 6) {
            Label {
                if let code = logged.code {
                    Text("Watched · \(EpisodePlace.short(code))")
                        .accessibilityLabel(Text("Watched · \(EpisodePlace.spoken(code))"))
                } else {
                    Text("Watched")
                }
            } icon: {
                Image(systemName: "checkmark.circle.fill")
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(Color.accentColor)

            if let name = logged.name {
                Text(name)
                    .font(.title2.bold())
                    .accessibilityAddTraits(.isHeader)
            }

            Text("\(logged.titleName) · Today, \(logged.watchedAt.formatted(date: .omitted, time: .shortened))")
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)

            if logged.queued {
                Label("Saved. It will be sent as soon as possible.", systemImage: "icloud.and.arrow.up")
                    .font(.footnote)
                    .foregroundStyle(Color.textSecondary)
                    .padding(.top, 4)
            }
        }
    }

    /// Side by side while both fit; stacked at large text sizes, where a
    /// one-line "Next: S01E04 Name" squeezed beside Done would be cut to
    /// nothing.
    private var actions: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) { doneButton(fills: logged.next == nil); nextButton }
            VStack(spacing: 10) { nextButton; doneButton(fills: true) }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(.bar)
    }

    private func doneButton(fills: Bool) -> some View {
        Button {
            // The presenter asks once the sheet has gone (#255).
            if ReviewPrompt().shouldAsk(rating: review.rating, streak: logged.streak?.current) {
                happyMoment()
            }
            dismiss()
        } label: {
            Text("Done")
                .frame(maxWidth: fills ? .infinity : nil)
        }
        .buttonStyle(.bordered)
        .controlSize(.large)
    }

    @ViewBuilder
    private var nextButton: some View {
        if let next = logged.next {
            Button(action: markNext) {
                Group {
                    // Read short, heard in full (#347).
                    if let name = next.name {
                        Text("Next: \(EpisodePlace.short(next.code)) \(name)")
                            .accessibilityLabel(Text("Next: \(EpisodePlace.spoken(next.code)) \(name)"))
                    } else {
                        Text("Mark \(EpisodePlace.short(next.code)) watched")
                            .accessibilityLabel(Text("Mark \(EpisodePlace.spoken(next.code)) watched"))
                    }
                }
                .lineLimit(1)
                .frame(maxWidth: .infinity)
            }
            .prominentAction()
            .controlSize(.large)
            .disabled(isMarking)
        }
    }
}

/// One viewing, or a season or series watched to its end (#482), as a
/// story-sized card (#257): the poster, the episode, the
/// stars and the mood. The note stays private, as the sheet promises.
struct LogShareCard: View {
    /// What the card shows, taken from the sheet; never the note.
    struct Content: Sendable {
        /// The episode's place as it is shown, or the season's name.
        let place: String?
        let name: String?
        let titleName: String
        let rating: Int?
        let mood: ReviewWatch.Mood?

        init(logged: TitleDetailModel.LoggedEpisode, review: TitleDetailModel.LoggedEpisode.Review) {
            place = logged.code.map { EpisodePlace.short($0) }
            name = logged.name
            titleName = logged.titleName
            rating = review.rating
            mood = review.mood
        }

        /// A whole season, or the series without one (#482). No rating or
        /// mood: those are of an episode.
        init(watching season: String?, of titleName: String) {
            place = season
            name = nil
            self.titleName = titleName
            rating = nil
            mood = nil
        }
    }

    let content: Content
    let poster: UIImage?

    @MainActor
    static func png(_ content: Content, posterUrl: String?) async -> Data? {
        let poster = await ShareCardRenderer.poster(posterUrl)
        return render(content, poster: poster)
    }

    @MainActor
    private static func render(_ content: Content, poster: UIImage?) -> Data? {
        ShareCardRenderer.png(of: LogShareCard(content: content, poster: poster))
    }

    var body: some View {
        ShareCardCanvas {
            VStack(alignment: .leading, spacing: 14) {
                ShareCardPoster(image: poster, title: content.titleName, cornerRadius: 14)
                    .frame(width: 170)
                    .frame(maxWidth: .infinity)
                    .padding(.bottom, 8)
                Group {
                    if let place = content.place {
                        Text("Watched · \(place)")
                    } else {
                        Text("Watched")
                    }
                }
                .font(.system(size: 16, weight: .semibold))
                .textCase(.uppercase)
                .foregroundStyle(Color.accentColor)
                // The episode's name as the headline; else the title's own.
                Text(verbatim: content.name ?? content.titleName)
                    .font(.system(size: 28, weight: .heavy))
                    .lineLimit(2)
                    .minimumScaleFactor(0.7)
                if content.name != nil {
                    Text(verbatim: content.titleName)
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(Color.textSecondary)
                        .lineLimit(1)
                }
                if let rating = content.rating {
                    ShareCardStars(rating: rating)
                        .padding(.top, 6)
                }
                if let mood = content.mood {
                    Text(verbatim: "\(MoodChips.emoji(mood)) \(MoodChips.label(mood))")
                        .font(.system(size: 18, weight: .semibold))
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(Color.cardBackground, in: Capsule())
                }
            }
        }
    }
}

/// "6-day streak. Your best is 9." Only from two days: a one-day streak is
/// just today, and congratulating it would be noise.
private struct StreakLine: View {
    let streak: TitleDetailModel.LoggedEpisode.Streak

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "flame.fill")
                .font(.title3)
                .foregroundStyle(Color.accentColor)
                .frame(width: 40, height: 40)
                .background(Color.accentColor.opacity(0.16), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(streak.current)-day streak")
                    .font(.headline)
                Group {
                    if streak.current >= streak.longest {
                        Text("Your longest yet.")
                    } else {
                        Text("Your best is \(streak.longest) days.")
                    }
                }
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Five stars holding the ten-point scale: half a star is the odd number,
/// a whole star the even one, as rating apps people already know do it.
/// A finger can slide across the row to pick a value, so the halves need no
/// precise tap; tapping the current value again takes the rating back.
struct RatingBlock: View {
    let title: LocalizedStringKey
    let rating: Int?
    let isBusy: Bool
    let setRating: (Int?) -> Void

    @ScaledMetric(relativeTo: .largeTitle) private var starSize: CGFloat = 34
    /// The drag under way, nil otherwise. Gesture state, so it resets itself
    /// when the scroll view or the sheet takes the touch over and the drag
    /// never ends.
    @GestureState private var slide: Slide?
    /// How the latest drag began, for its end: the state above may be gone by
    /// then.
    @State private var begun: Slide?

    /// Counts taps, for the click a slide gives with each value.
    @State private var taps = 0

    /// Written out: the private state above would make the one Swift gives
    /// private too, and the title screen and the history's editor use this
    /// block as well.
    init(
        title: LocalizedStringKey = "Rate this episode", rating: Int?, isBusy: Bool,
        setRating: @escaping (Int?) -> Void
    ) {
        self.title = title
        self.rating = rating
        self.isBusy = isBusy
        self.setRating = setRating
    }

    /// The value under the finger while it slides.
    private var dragging: Int? { slide?.value }
    private var shown: Int? { dragging ?? rating }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text(title)
                    .font(.headline)
                Spacer()
                Group {
                    if let shown {
                        Text("\(shown) / 10")
                    } else {
                        Text("Not rated")
                    }
                }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Color.textSecondary)
                .monospacedDigit()
            }

            stars
                .disabled(isBusy)
                .accessibilityElement()
                .accessibilityLabel("Your rating out of ten")
                .accessibilityValue(rating.map { Text("\($0) out of 10") } ?? Text("Not rated"))
                .accessibilityAdjustableAction { direction in
                    switch direction {
                    case .increment: commit(min(10, (rating ?? 0) + 1), toggles: false)
                    case .decrement:
                        let lower = (rating ?? 0) - 1
                        commit(lower > 0 ? lower : nil, toggles: false)
                    @unknown default: break
                    }
                }
                .accessibilityActions {
                    if rating != nil {
                        Button("Remove rating") { commit(nil, toggles: false) }
                    }
                }

            Text("Slide across the stars, or tap. Tap your rating again to remove it.")
                .font(.footnote)
                .foregroundStyle(Color.textSecondary)
        }
        .sensoryFeedback(.selection, trigger: dragging) { _, new in new != nil }
        .sensoryFeedback(.selection, trigger: taps)
    }

    private var stars: some View {
        // Capped, or five stars at the largest text sizes overflow the sheet.
        let size = min(starSize, 52)
        let cell = size + 12
        return HStack(spacing: 0) {
            ForEach(1...5, id: \.self) { star in
                Image(systemName: symbol(for: star))
                    .font(.system(size: size))
                    .foregroundStyle(fill(of: star) > 0 ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(Color.controlOutline))
                    .frame(width: cell, height: cell)
            }
        }
        .contentShape(Rectangle())
        // Beside the scrolling it stands in, not instead of it: a drag of its
        // own would stop the screen from scrolling with a finger that starts
        // here.
        .simultaneousGesture(sliding(cell: cell).exclusively(before: tapping(cell: cell)))
    }

    /// Only a tap takes the rating back. It counts only when no slide began,
    /// for a tap on iOS may move further than a short slide.
    private func tapping(cell: CGFloat) -> some Gesture {
        SpatialTapGesture()
            .onEnded { tap in
                guard !isBusy else { return }
                taps += 1
                commit(value(at: tap.location.x, cell: cell))
            }
    }

    private func sliding(cell: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 10)
            .updating($slide) { drag, state, _ in
                var now = state ?? Slide(drag)
                now.value = now.isSideways && !isBusy ? value(at: drag.location.x, cell: cell) : nil
                state = now
            }
            .onChanged { drag in
                if begun?.start != drag.startLocation { begun = Slide(drag) }
            }
            .onEnded { drag in
                let slide = begun?.start == drag.startLocation ? begun : nil
                begun = nil
                if (slide ?? Slide(drag)).isSideways {
                    commit(value(at: drag.location.x, cell: cell), toggles: false)
                }
            }
    }

    /// One drag. Which way it goes is settled once, as it begins, as Android
    /// does: a finger that scrolls the screen must not leave a rating behind,
    /// and one that slides back to where it began still means the value there.
    private struct Slide {
        let start: CGPoint
        let isSideways: Bool
        /// The value under the finger.
        var value: Int?

        init(_ drag: DragGesture.Value) {
            start = drag.startLocation
            isSideways = abs(drag.translation.width) > abs(drag.translation.height) * 1.5
        }
    }

    /// 1 to 10 for a point along the row: each star's left half is the odd
    /// value, its right half the even one.
    private func value(at x: CGFloat, cell: CGFloat) -> Int {
        let halves = Int((x / (cell / 2)).rounded(.up))
        return min(10, max(1, halves))
    }

    /// 0 empty, 1 half, 2 full.
    private func fill(of star: Int) -> Int {
        max(0, min(2, (shown ?? 0) - (star - 1) * 2))
    }

    private func symbol(for star: Int) -> String {
        switch fill(of: star) {
        case 2: "star.fill"
        case 1: "star.leadinghalf.filled"
        default: "star"
        }
    }

    private func commit(_ value: Int?, toggles: Bool = true) {
        guard !isBusy else { return }
        let next = toggles && value == rating ? nil : value
        guard next != rating else { return }
        setRating(next)
    }
}

/// One mood for the episode, as chips that wrap. Tapping the chosen one again
/// takes it back.
struct MoodChips: View {
    let mood: ReviewWatch.Mood?
    let pick: (ReviewWatch.Mood?) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("How was it?").font(.headline)
            ChipFlow(spacing: 8) {
                ForEach(ReviewWatch.Mood.allCases.filter { $0 != .unknownDefaultOpenApi }, id: \.self) { option in
                    let selected = option == mood
                    Button {
                        pick(selected ? nil : option)
                    } label: {
                        Text(verbatim: "\(Self.emoji(option)) \(Self.label(option))")
                            .font(.subheadline.weight(.medium))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .frame(minHeight: 44)
                            .background(
                                selected ? AnyShapeStyle(Color.accentColor.opacity(0.2)) : AnyShapeStyle(Color(uiColor: .tertiarySystemFill)),
                                in: Capsule())
                            .overlay(Capsule().strokeBorder(selected ? Color.accentColor : .clear, lineWidth: 1.5))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(Self.label(option)))
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
        }
        .sensoryFeedback(.selection, trigger: mood)
    }

    // nonisolated: a viewing is described off the main actor too.
    nonisolated static func emoji(_ mood: ReviewWatch.Mood) -> String {
        switch mood {
        case .hooked: "🍿"
        case .mindBlown: "🤯"
        case .laughed: "😂"
        case .moved: "🥹"
        case .tense: "😬"
        case .meh: "😐"
        case .unknownDefaultOpenApi: ""
        }
    }

    nonisolated static func label(_ mood: ReviewWatch.Mood) -> String {
        switch mood {
        case .hooked: String(localized: "Hooked")
        case .mindBlown: String(localized: "Mind-blown")
        case .laughed: String(localized: "Laughed")
        case .moved: String(localized: "Moved")
        case .tense: String(localized: "Tense")
        case .meh: String(localized: "Meh")
        case .unknownDefaultOpenApi: ""
        }
    }
}

/// What was said about one viewing on the sheet above, read back in the
/// history and the diary (#456): the rating and the mood on one line, the
/// note under them. Nothing where nothing was said.
struct ViewingReview: View {
    let event: WatchEventResponse

    var body: some View {
        if event.rating != nil || event.moodText != nil {
            // Under each other where large text leaves no room side by side.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) { rating; mood }.lineLimit(1)
                VStack(alignment: .leading, spacing: 2) { rating; mood }
            }
            .font(.caption)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: event.reviewHeard.joined(separator: ", ")))
        }
        if let note = event.note {
            // Two lines of the note, not of the breaks in it.
            Text(verbatim: note.split(whereSeparator: \.isNewline).joined(separator: " "))
                .font(.caption)
                .foregroundStyle(Color.textSecondary)
                .lineLimit(2)
                .accessibilityLabel(Text(verbatim: note))
        }
    }

    @ViewBuilder
    private var rating: some View {
        if let rating = event.rating {
            HStack(spacing: 3) {
                Image(systemName: "star.fill").imageScale(.small)
                Text("\(rating) / 10").monospacedDigit()
            }
            .fontWeight(.semibold)
            // Accent, as on the sheet: their own opinion, not TMDB's.
            .foregroundStyle(Color.accentColor)
        }
    }

    @ViewBuilder
    private var mood: some View {
        if let mood = event.moodText {
            Text(verbatim: "\(mood.emoji) \(mood.label)").foregroundStyle(Color.textSecondary)
        }
    }
}

extension WatchEventResponse {
    /// The mood as the sheet offers it; nil for none, and for one that a
    /// newer server knows and this app does not.
    var moodText: (emoji: String, label: String)? {
        guard let known = knownMood else { return nil }
        return (MoodChips.emoji(known), MoodChips.label(known))
    }

    /// What was said about this viewing, to be put right in the history. A
    /// mood this app does not know cannot be sent back: saving clears it.
    var review: TitleDetailModel.LoggedEpisode.Review {
        .init(rating: rating, mood: knownMood, note: note ?? "")
    }

    private var knownMood: ReviewWatch.Mood? {
        guard let mood, mood != .unknownDefaultOpenApi else { return nil }
        return ReviewWatch.Mood(rawValue: mood.rawValue)
    }

    /// The rating and the mood as VoiceOver says them.
    var reviewHeard: [String] {
        [rating.map { String(localized: "\($0) out of 10") }, moodText?.label].compactMap { $0 }
    }
}
