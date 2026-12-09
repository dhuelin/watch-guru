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
    @State private var drag: CGSize = .zero
    @State private var leaving: TasteSetupModel.Verdict?
    @State private var details: OpenCard?
    @State private var armed: TasteSetupModel.Verdict?

    /// How far a card travels before letting go counts as a swipe.
    private let threshold: CGFloat = 110

    var body: some View {
        VStack(spacing: 0) {
            header
            learning
                .padding(.top, 10)
            stack
                .padding(.top, 12)
            buttons
                .padding(.top, 16)
            caption
                .padding(.top, 8)
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 12)
        .frame(maxWidth: 560)
        .sensoryFeedback(.selection, trigger: armed)
        .sensoryFeedback(.impact(weight: .light), trigger: model.swipedCount)
        .sheet(item: $details) { open in
            let card = open.card
            TasteDetailsSheet(card: card) { verdict in
                details = nil
                if model.cards.first?.providerId == card.providerId {
                    model.swipe(verdict)
                }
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
                .disabled(model.history.isEmpty)
                .accessibilityLabel("Undo last swipe")

                Spacer()
                Text("\(model.swipedCount) of about \(model.suggested)")
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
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
                .foregroundStyle(.secondary)
                .textCase(.uppercase)
            let top = (model.profile?.topGenres ?? []).prefix(3)
            if top.isEmpty {
                Text("Swipe to start")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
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
                    .scaleEffect(leaving == nil ? 0.94 : 1)
                    .offset(y: leaving == nil ? 14 : 0)
                    .opacity(0.7)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                    .id("next-\(next.providerId)")
            }
            if let card = model.cards.first {
                TasteCardView(card: card, drag: drag, onDetails: { details = OpenCard(card: card) })
                    .offset(drag)
                    .rotationEffect(.degrees(reduceMotion ? 0 : Double(drag.width / 18)))
                    .opacity(reduceMotion && leaving != nil ? 0 : 1)
                    .gesture(dragGesture)
                    .accessibilityElement(children: .combine)
                    .accessibilityAction(named: Text("Seen it")) { decide(.seen) }
                    .accessibilityAction(named: Text("Want to watch")) { decide(.want) }
                    .accessibilityAction(named: Text("Not interested")) { decide(.notInterested) }
                    .accessibilityAction(named: Text("Don't know it")) { decide(.skip) }
                    .accessibilityAction(named: Text("Show details")) { details = OpenCard(card: card) }
                    .id(card.providerId)
                    .zIndex(1)
            } else if model.isLoading {
                ProgressView()
            } else if let failure = model.failure {
                FailureView(failure: failure) { Task { await model.loadMoreIfNeeded() } }
            } else {
                VStack(spacing: 12) {
                    Text("That's all for now")
                        .font(.title2.bold())
                    Text("You have sorted every card we had. More arrive as new titles come out.")
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    Button("See your taste", action: done)
                        .buttonStyle(.borderedProminent)
                        .buttonBorderShape(.capsule)
                }
                .padding(32)
            }
        }
        .frame(maxHeight: .infinity)
    }

    private var buttons: some View {
        HStack(spacing: 14) {
            RoundAction(systemImage: "xmark", tint: .orange, label: "Not interested") { decide(.notInterested) }
            Button {
                decide(.skip)
            } label: {
                Text("Don't know")
                    .font(.subheadline.weight(.semibold))
                    .padding(.horizontal, 16)
                    .frame(minHeight: 48)
                    .overlay(Capsule().strokeBorder(.secondary.opacity(0.4)))
            }
            .buttonStyle(.plain)
            .foregroundStyle(.secondary)
            .accessibilityLabel("Don't know it")
            RoundAction(systemImage: "bookmark", tint: .accentColor, label: "Want to watch") { decide(.want) }
            RoundAction(systemImage: "checkmark", tint: .green, label: "Seen it") { decide(.seen) }
        }
        .disabled(model.cards.isEmpty || leaving != nil)
    }

    private var caption: some View {
        Group {
            switch model.lastAction {
            case .seen: Text("Marked as seen")
            case .want: Text("Added to your watchlist")
            case .notInterested: Text("Not for you. It can come back in a few months.")
            case .skip: Text("Skipped")
            case nil: Text("Drag the card, or use the buttons")
            }
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
        .frame(minHeight: 18)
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
        guard leaving == nil, !model.cards.isEmpty else { return }
        leaving = verdict
        let exit: CGSize = switch verdict {
        case .seen: CGSize(width: 700, height: drag.height)
        case .notInterested: CGSize(width: -700, height: drag.height)
        case .want: CGSize(width: drag.width, height: -1000)
        case .skip: CGSize(width: 0, height: 0)
        }
        withAnimation(.easeIn(duration: 0.22)) {
            if !reduceMotion && verdict != .skip { drag = exit }
        }
        Task {
            try? await Task.sleep(for: .milliseconds(220))
            model.swipe(verdict)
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
            if let url = card.posterUrl.flatMap(URL.init(string:)) {
                AsyncImage(url: url) { image in
                    image.resizable().scaledToFill()
                } placeholder: {
                    ProgressView()
                }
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
        .shadow(color: .black.opacity(0.3), radius: 16, y: 10)
        .environment(\.colorScheme, .dark)
    }

    private var kindBadge: some View {
        HStack(spacing: 4) {
            Text(card.titleType == .movie ? "Movie" : "Series")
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
                    .foregroundStyle(.white)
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
        case .popular: return nil
        }
    }

    private var metaLine: String? {
        var parts = card.genres
        if let rating = card.providerRating, rating > 0 {
            parts.append("★ " + rating.formatted(.number.precision(.fractionLength(1))))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// SEEN, WANT and NOPE, fading in with the drag.
    private var stamps: some View {
        ZStack {
            stamp("SEEN", color: .green, angle: -14, strength: drag.width / 110)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(.top, 70).padding(.leading, 20)
            stamp("NOPE", color: .orange, angle: 14, strength: -drag.width / 110)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                .padding(.top, 70).padding(.trailing, 20)
            stamp("WANT", color: .accentColor, angle: 0,
                  strength: abs(drag.width) < 60 ? -drag.height / 110 : 0)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .center)
        }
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
                    HStack(spacing: 8) {
                        Button("Not for me") { decide(.notInterested) }
                            .buttonStyle(.bordered)
                            .tint(.orange)
                        Button("Want it") { decide(.want) }
                            .buttonStyle(.borderedProminent)
                        Button("Seen it") { decide(.seen) }
                            .buttonStyle(.bordered)
                            .tint(.green)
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
}

/// A card whose details are open. Its own type rather than making the
/// generated `TasteCard` Identifiable from outside its module.
private struct OpenCard: Identifiable {
    let card: TasteCard
    var id: String { "\(card.titleType.rawValue):\(card.providerId)" }
}
