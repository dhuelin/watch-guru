import SwiftUI
import WatchGuruAPI

/// The swipe deck: right for seen, up for want to watch, left for not
/// interested, and a button for "don't know it".
///
/// The buttons under the card do exactly what the gestures do, so the deck
/// works one-handed, without swiping at all, and with VoiceOver, where the
/// same four choices are the card's actions.
struct TasteDeckStep: View {

    let model: TasteSetupModel
    let done: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var drag: CGSize = .zero
    @State private var leaving: TasteSetupModel.Verdict?
    @State private var details: OpenCard?
    @State private var armed: TasteSetupModel.Verdict?

    /// How far a card travels before letting go counts as a swipe.
    private let threshold: CGFloat = 110

    var body: some View {
        VStack(spacing: 0) {
            header
            // First to go where large text needs the room for the card.
            if !typeSize.isAccessibilitySize {
                learning
                    .padding(.top, 10)
            }
            stack
                .padding(.top, 12)
            buttons
                .padding(.top, 16)
            caption
                .padding(.top, 4)
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 12)
        .frame(maxWidth: 560)
        // Nothing here scrolls, as the card has to stay under the finger:
        // past this size the words around it ran off the screen. The same
        // limit as on the card; the details sheet has text at any size.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .sensoryFeedback(.selection, trigger: armed)
        .sensoryFeedback(.impact(weight: .light), trigger: model.swipedCount)
        .sheet(item: $details) { open in
            let card = open.card
            TasteDetailsSheet(card: card) { verdict in
                details = nil
                // Sorts the card the sheet was opened for, and only if it is
                // still on top.
                let sorted = withAnimation(reduceMotion ? nil : .snappy) {
                    model.swipe(verdict, cardKey: open.id)
                }
                if sorted { announce(verdict) }
            }
        }
    }

    // MARK: Parts

    private var header: some View {
        VStack(spacing: 10) {
            HStack {
                Button {
                    model.undo()
                } label: {
                    Image(systemName: "arrow.uturn.backward")
                        .font(.body.weight(.semibold))
                        .frame(width: 44, height: 44)
                        .background(.quaternary.opacity(0.5), in: Circle())
                }
                // Not while a card is flying out: its verdict would land on
                // the card the undo brings back.
                .disabled(model.history.isEmpty || leaving != nil)
                .accessibilityLabel("Undo last swipe")

                Spacer()
                Text("\(model.swipedCount) of about \(model.suggested)")
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
                    .multilineTextAlignment(.center)
                Spacer()

                Button("Done", action: done)
                    .font(.body.weight(.semibold))
                    .frame(minWidth: 44, minHeight: 44)
            }
            ProgressView(value: Double(min(model.swipedCount, model.suggested)), total: Double(model.suggested))
                .tint(Color.accentColor)
        }
    }

    private var learning: some View {
        HStack(spacing: 6) {
            Text("Learning")
                .font(.caption.weight(.semibold))
                .foregroundStyle(Color.textSecondary)
                .textCase(.uppercase)
            let top = (model.profile?.topGenres ?? []).prefix(3)
            if top.isEmpty {
                Text("Swipe to start")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Color.textSecondary)
            } else {
                ForEach(Array(top), id: \.genre) { share in
                    Text(verbatim: TasteGenreName.label(share.genre.rawValue))
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(Color.accentColor.opacity(0.15), in: Capsule())
                        .foregroundStyle(Color.accentColor)
                }
            }
            Spacer(minLength: 0)
        }
        .frame(minHeight: 26)
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private var stack: some View {
        ZStack {
            if let next = model.cards.dropFirst().first {
                TasteCardView(card: next, drag: .zero, onDetails: {})
                    .scaleEffect(leaving == nil || reduceMotion ? 0.94 : 1)
                    .offset(y: leaving == nil || reduceMotion ? 14 : 0)
                    .opacity(0.7)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                    .id("next-" + TasteSetupModel.key(next))
            }
            if let card = model.cards.first {
                TasteCardView(card: card, drag: drag, onDetails: { details = OpenCard(card: card) })
                    .offset(drag)
                    .rotationEffect(.degrees(reduceMotion ? 0 : Double(drag.width / 18)))
                    .opacity(leaving != nil && (reduceMotion || leaving == .skip) ? 0 : 1)
                    .gesture(dragGesture)
                    .accessibilityElement(children: .combine)
                    .accessibilityAction(named: Text("Mark watched")) { decide(.seen) }
                    .accessibilityAction(named: Text("Add to Watchlist")) { decide(.want) }
                    .accessibilityAction(named: Text("Not interested")) { decide(.notInterested) }
                    .accessibilityAction(named: Text("Don't know it")) { decide(.skip) }
                    .accessibilityAction(named: Text("Show details")) { details = OpenCard(card: card) }
                    .id(TasteSetupModel.key(card))
                    .zIndex(1)
                    // After a swipe the card behind has already grown to
                    // full size, so it only needs to fade in (after a verdict
                    // in the details sheet, the sheet's dismissal covers it).
                    .transition(.asymmetric(insertion: .opacity, removal: .identity))
            } else if model.isLoading {
                ProgressView()
            } else if let failure = model.failure {
                FailureView(failure: failure) { Task { await model.loadMoreIfNeeded() } }
            } else {
                VStack(spacing: 12) {
                    Text("That's all for now")
                        .font(.title2.bold())
                    Text("You have sorted every card we had. More arrive as new titles come out.")
                        .foregroundStyle(Color.textSecondary)
                        .multilineTextAlignment(.center)
                    Button("See your taste", action: done)
                        .prominentAction()
                        .buttonBorderShape(.capsule)
                }
                .padding(32)
            }
        }
        .frame(maxHeight: .infinity)
    }

    private var buttons: some View {
        // Three round buttons and "Don't know" need about 340 points; with
        // large text or on a narrow phone "Don't know" moves under them.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 14) {
                notInterestedButton
                dontKnowButton
                wantButton
                seenButton
            }
            VStack(spacing: 10) {
                HStack(spacing: 20) {
                    notInterestedButton
                    wantButton
                    seenButton
                }
                dontKnowButton
            }
        }
        .disabled(model.cards.isEmpty || leaving != nil)
        // Pinned left to right: a swipe right is "Watched" in every language,
        // so the button for it stays on the right, under the stamp.
        .environment(\.layoutDirection, .leftToRight)
    }

    private var notInterestedButton: some View {
        RoundAction(systemImage: "xmark", tint: .caution, label: "Not interested") { decide(.notInterested) }
    }

    private var wantButton: some View {
        RoundAction(systemImage: "bookmark", tint: .accentColor, label: "Watchlist") { decide(.want) }
    }

    private var seenButton: some View {
        RoundAction(systemImage: "checkmark", tint: .positive, label: "Watched") { decide(.seen) }
    }

    private var dontKnowButton: some View {
        Button {
            decide(.skip)
        } label: {
            Text("Don't know")
                .font(.subheadline.weight(.semibold))
                .lineLimit(1)
                .fixedSize()
                .padding(.horizontal, 16)
                .frame(minHeight: 48)
                .overlay(Capsule().strokeBorder(Color.controlOutline))
        }
        .buttonStyle(.plain)
        .foregroundStyle(Color.textSecondary)
        .accessibilityLabel("Don't know it")
    }

    @ViewBuilder
    private var caption: some View {
        VStack(spacing: 6) {
            if model.canMarkStillWatching {
                Button {
                    model.markStillWatching()
                } label: {
                    Label("Still watching it? Keep it in Up Next", systemImage: "play.circle")
                        .font(.footnote.weight(.semibold))
                        .padding(.horizontal, 14)
                        .frame(minHeight: 36)
                        .background(Color.accentColor.opacity(0.15), in: Capsule())
                        // A 44 pt target around the 36 pt capsule (#230).
                        .padding(.vertical, 4)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(Color.accentColor)
                .transition(.opacity)
            } else {
                Group {
                    switch model.lastAction {
                    case .seen: Text("Marked as watched")
                    case .want: Text("Added to your Watchlist")
                    case .notInterested: Text("Not for you. It can come back in a few months.")
                    case .skip: Text("Skipped")
                    case nil: Text("Drag the card, or use the buttons")
                    }
                }
                .font(.footnote)
                .foregroundStyle(Color.textSecondary)
            }
            if model.unsaved > 0 {
                TasteUnsavedLine()
            }
        }
        .multilineTextAlignment(.center)
        .frame(minHeight: 18)
        .animation(.easeInOut(duration: 0.2), value: model.canMarkStillWatching)
    }

    /// Says what the swipe did, for VoiceOver users who cannot see the caption change.
    private func announce(_ verdict: TasteSetupModel.Verdict) {
        let text: String = switch verdict {
        case .seen: String(localized: "Marked as watched")
        case .want: String(localized: "Added to your Watchlist")
        case .notInterested: String(localized: "Not for you. It can come back in a few months.")
        case .skip: String(localized: "Skipped")
        }
        AccessibilityNotification.Announcement(text).post()
    }

    // MARK: Swiping

    private var dragGesture: some Gesture {
        DragGesture()
            .onChanged { value in
                guard leaving == nil else { return }
                drag = value.translation
                armed = verdict(for: value.translation)
            }
            .onEnded { value in
                guard leaving == nil else { return }
                if let verdict = verdict(for: value.predictedEndTranslation) ?? verdict(for: value.translation) {
                    decide(verdict)
                } else {
                    armed = nil
                    withAnimation(.spring(response: 0.35, dampingFraction: 0.7)) { drag = .zero }
                }
            }
    }

    private func verdict(for translation: CGSize) -> TasteSetupModel.Verdict? {
        if translation.width > threshold { return .seen }
        if translation.width < -threshold { return .notInterested }
        if translation.height < -threshold, abs(translation.width) < threshold { return .want }
        return nil
    }

    /// Sends the card off the way the verdict points, then sorts it.
    private func decide(_ verdict: TasteSetupModel.Verdict) {
        guard leaving == nil, let top = model.cards.first else { return }
        let key = TasteSetupModel.key(top)
        let exit: CGSize = switch verdict {
        case .seen: CGSize(width: 700, height: drag.height)
        case .notInterested: CGSize(width: -700, height: drag.height)
        case .want: CGSize(width: drag.width, height: -1000)
        case .skip: CGSize(width: drag.width, height: drag.height + 40)
        }
        // Inside the animation, so "Don't know" fades rather than vanishes.
        withAnimation(.easeIn(duration: 0.22)) {
            leaving = verdict
            if !reduceMotion { drag = exit }
        }
        Task {
            try? await Task.sleep(for: .milliseconds(220))
            // Animated, so the next card's entrance plays.
            let sorted = withAnimation(reduceMotion ? nil : .snappy) {
                model.swipe(verdict, cardKey: key)
            }
            if sorted { announce(verdict) }
            var instant = Transaction()
            instant.disablesAnimations = true
            withTransaction(instant) {
                drag = .zero
                leaving = nil
                armed = nil
            }
        }
    }
}

private struct RoundAction: View {
    let systemImage: String
    let tint: Color
    let label: LocalizedStringKey
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.title2.weight(.bold))
                .foregroundStyle(tint)
                .frame(width: 60, height: 60)
                .overlay(Circle().strokeBorder(tint, lineWidth: 2))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

// MARK: - Card

/// One card: the poster, what the title is, and why it is here.
struct TasteCardView: View {

    let card: TasteCard
    let drag: CGSize
    let onDetails: () -> Void

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            Rectangle().fill(.quaternary)
            // The card under this one is drawn too, so its poster is already
            // loading by the time it reaches the top.
            if let url = card.posterUrl.flatMap(URL.init(string:)) {
                // Without a picture the card is as it is for a title that has
                // none: its name is written below.
                RemoteImage(url: url) { ProgressView() } fallback: { Color.clear }
            }
            LinearGradient(colors: [.clear, .black.opacity(0.85)], startPoint: .center, endPoint: .bottom)

            stamps

            VStack(alignment: .leading, spacing: 0) {
                kindBadge
                Spacer()
                caption
            }
            .padding(20)
        }
        .aspectRatio(Artwork.posterAspectRatio, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: 24))
        // The card has a fixed shape: past this size the caption would push
        // the title off it. The details sheet has the full text at any size.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .shadow(color: .black.opacity(0.3), radius: 16, y: 10)
        .environment(\.colorScheme, .dark)
    }

    private var kindBadge: some View {
        HStack(spacing: 4) {
            Text(card.titleType == .movie ? "Film" : "Series")
            if let year = card.releaseDate.map({ Calendar.current.component(.year, from: $0) }) {
                Text(verbatim: "· \(year)")
            }
        }
        .font(.caption.weight(.bold))
        .textCase(.uppercase)
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(.black.opacity(0.45), in: RoundedRectangle(cornerRadius: 10))
        .foregroundStyle(.white)
    }

    private var caption: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let reason = reasonText {
                reason
                    .font(.caption.weight(.semibold))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(Color.accentColor, in: RoundedRectangle(cornerRadius: 10))
                    .foregroundStyle(Color.onAccent)
            }
            Button(action: onDetails) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .bottom, spacing: 12) {
                        Text(verbatim: card.title)
                            .font(.title.bold())
                            .multilineTextAlignment(.leading)
                            .lineLimit(3)
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.up.circle.fill")
                            .font(.title2)
                            .symbolRenderingMode(.hierarchical)
                    }
                    if let meta = metaLine {
                        Text(verbatim: meta)
                            .font(.subheadline)
                            .foregroundStyle(.white.opacity(0.85))
                    }
                    if let overview = card.overview, !overview.isEmpty {
                        Text(verbatim: overview)
                            .font(.subheadline)
                            .foregroundStyle(.white.opacity(0.8))
                            .lineLimit(3)
                            .multilineTextAlignment(.leading)
                    }
                    Text("Tap for details")
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(Color.accentColor)
                }
                .foregroundStyle(.white)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Shows everything about this title")
        }
    }

    private var reasonText: Text? {
        switch card.reason {
        case .becauseYouLiked:
            if let liked = card.becauseOf { return Text("Because you liked \(liked)") }
            return Text("Picked for you")
        case .yourGenres: return Text("In your genres")
        case .somethingNew: return Text("Trying something new")
        case .popular, .unknownDefaultOpenApi: return nil
        }
    }

    private var metaLine: String? {
        var parts = card.genres
        if let rating = card.providerRating, rating > 0 {
            parts.append("★ " + rating.formatted(.number.precision(.fractionLength(1))))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// WATCHED, WATCHLIST and NOPE, fading in with the drag.
    private var stamps: some View {
        ZStack {
            stamp("WATCHED", color: .green, angle: -14, strength: drag.width / 110) // a11y: glyph on artwork
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(.top, 70).padding(.leading, 20)
            stamp("NOPE", color: .orange, angle: 14, strength: -drag.width / 110) // a11y: glyph on artwork
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                .padding(.top, 70).padding(.trailing, 20)
            stamp("WATCHLIST", color: .accentColor, angle: 0,
                  strength: abs(drag.width) < 60 ? -drag.height / 110 : 0)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .center)
        }
        // WATCHED where the card goes when swiped right, whatever the language.
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityHidden(true)
    }

    private func stamp(_ text: LocalizedStringKey, color: Color, angle: Double, strength: CGFloat) -> some View {
        Text(text)
            .font(.system(size: 34, weight: .heavy))
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(color, lineWidth: 4))
            .foregroundStyle(color)
            .rotationEffect(.degrees(angle))
            .opacity(Double(max(0, min(1, strength))))
    }
}

// MARK: - Details

/// Everything about a card's title, from the app's own title screen, with the
/// four choices at the bottom so a decision does not need a trip back.
private struct TasteDetailsSheet: View {

    let card: TasteCard
    let decide: (TasteSetupModel.Verdict) -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ProviderTitleView(title: ProviderTitle(card))
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { dismiss() }
                    }
                }
                .safeAreaInset(edge: .bottom) {
                    // One row while it fits; stacked at large text sizes.
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 8) { decisionButtons }
                        VStack(spacing: 8) { decisionButtons }
                    }
                    .controlSize(.large)
                    .buttonBorderShape(.capsule)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .background(.bar)
                }
        }
        .presentationDragIndicator(.visible)
    }

    @ViewBuilder
    private var decisionButtons: some View {
        Button("Not interested") { decide(.notInterested) }
            .buttonStyle(.bordered)
            .tint(Color.caution)
        Button("Watchlist") { decide(.want) }
            .prominentAction()
        Button("Watched") { decide(.seen) }
            .buttonStyle(.bordered)
            .tint(Color.positive)
    }
}

/// A card whose details are open. Its own type rather than making the
/// generated `TasteCard` Identifiable from outside its module.
private struct OpenCard: Identifiable {
    let card: TasteCard
    var id: String { "\(card.titleType.rawValue):\(card.providerId)" }
}
