import SwiftUI
import WatchGuruAPI

/// How hard a quiz is (#151): what its author says, and what its players say.
/// One app-side type for the several the API generator makes of the same enum.
enum QuizLevel: String, CaseIterable, Identifiable, Hashable {
    case easy = "EASY" // not copy
    case medium = "MEDIUM" // not copy
    case hard = "HARD" // not copy

    var id: Self { self }

    var label: String {
        switch self {
        case .easy: String(localized: "Easy")
        case .medium: String(localized: "Medium")
        case .hard: String(localized: "Hard")
        }
    }

    var color: Color {
        switch self {
        case .easy: .positive
        case .medium: .caution
        case .hard: .negative
        }
    }

    init?(_ raw: String?) {
        guard let raw, let level = QuizLevel(rawValue: raw) else { return nil }
        self = level
    }
}

extension QuizSummaryResponse {
    var level: QuizLevel { QuizLevel(difficulty.rawValue) ?? .medium }
    var playerLevel: QuizLevel? { QuizLevel(playerDifficulty?.rawValue) }
    var yourLevel: QuizLevel? { QuizLevel(yourDifficulty?.rawValue) }

    /// What the quiz covers of a series: "Seasons 1–2", "Season 1"; nil for all of it.
    var seasonScope: String? {
        guard let upToSeason else { return nil }
        return upToSeason == 1
            ? String(localized: "Season 1 only")
            : String(localized: "Seasons 1–\(upToSeason)")
    }
}

extension FlagQuiz.Reason {
    var label: String {
        switch self {
        case .wrongAnswer: String(localized: "Wrong answer")
        case .unclear: String(localized: "Unclear or misleading")
        case .spoiler: String(localized: "Spoiler not marked")
        case .offensive: String(localized: "Offensive")
        case .spam: String(localized: "Spam or advertising")
        case .wrongTitle: String(localized: "About a different title")
        case .duplicate: String(localized: "Copy of another quiz")
        case .other: String(localized: "Something else")
        }
    }

    /// The reasons that fit one question, as the server takes them.
    static let forQuestion: [FlagQuiz.Reason] = [.wrongAnswer, .unclear, .spoiler, .offensive, .other]
    /// The reasons that fit a whole quiz.
    static let forQuiz: [FlagQuiz.Reason] = [.offensive, .spam, .spoiler, .wrongTitle, .duplicate, .other]
    /// Before taking a quiz only what shows on its face can be judged.
    static let forUntakenQuiz: [FlagQuiz.Reason] = [.offensive, .spam]
}

/// A small coloured capsule: how hard a quiz is.
struct DifficultyPill: View {
    let level: QuizLevel

    var body: some View {
        Text(verbatim: level.label)
            .font(.caption.weight(.semibold))
            .padding(.horizontal, 8)
            .padding(.vertical, 2)
            .foregroundStyle(level.color)
            .background(level.color.opacity(0.15), in: Capsule())
    }
}

/// Average stars and how many gave them, "★ 4.3 (12)"; nothing before anybody rated.
struct StarsSummary: View {
    let average: Double?
    let count: Int

    var body: some View {
        if let average, count > 0 {
            HStack(spacing: 2) {
                Image(systemName: "star.fill").foregroundStyle(.yellow) // a11y: glyph, the number beside it says it
                Text(verbatim: average.formatted(.number.precision(.fractionLength(1))))
                Text(verbatim: "(\(count))").foregroundStyle(.secondary)
            }
            .font(.caption)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(count == 1
                ? Text("Rated \(average.formatted(.number.precision(.fractionLength(1)))) of 5 by 1 player")
                : Text("Rated \(average.formatted(.number.precision(.fractionLength(1)))) of 5 by \(count) players"))
        }
    }
}

/// After a quiz: the player's stars and how hard it felt. Each tap is saved
/// at once, and either may be changed later.
struct RateQuizSection: View {
    let quizId: Int64
    let initialStars: Int?
    let initialLevel: QuizLevel?
    /// Called with the card as the server now has it.
    let rated: (QuizSummaryResponse) -> Void

    @Environment(Session.self) private var session
    @State private var stars: Int?
    @State private var level: QuizLevel?
    @State private var failure: String?

    var body: some View {
        Section {
            HStack(spacing: 4) {
                ForEach(1...5, id: \.self) { value in
                    Button {
                        Task { await save(stars: value, level: nil) }
                    } label: {
                        Image(systemName: value <= (stars ?? 0) ? "star.fill" : "star")
                            .font(.title2)
                            .foregroundStyle(value <= (stars ?? 0) ? AnyShapeStyle(.yellow) : AnyShapeStyle(.secondary)) // a11y: glyph, filled vs outline
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel(value == 1 ? Text("1 star") : Text("\(value) stars"))
                    .accessibilityAddTraits(stars == value ? .isSelected : [])
                }
            }
            .frame(maxWidth: .infinity)
            Picker("How hard was it?", selection: Binding(
                get: { level },
                set: { new in if let new { Task { await save(stars: nil, level: new) } } }
            )) {
                ForEach(QuizLevel.allCases) { Text(verbatim: $0.label).tag(Optional($0)) }
            }
            .pickerStyle(.segmented)
            if let failure {
                Text(verbatim: failure).font(.footnote).foregroundStyle(Color.negative)
            }
        } header: {
            Text("Rate this quiz")
        } footer: {
            Text("Your rating helps others find the best quizzes. How hard was it for you?")
        }
        .onAppear {
            if stars == nil { stars = initialStars }
            if level == nil { level = initialLevel }
        }
    }

    private func save(stars newStars: Int?, level newLevel: QuizLevel?) async {
        let before = (stars, level)
        if let newStars { stars = newStars }
        if let newLevel { level = newLevel }
        failure = nil
        do {
            rated(try await session.client.rateQuiz(id: quizId, stars: newStars, difficulty: newLevel))
        } catch {
            (stars, level) = before
            failure = error.socialMessage
        }
    }
}

/// Flagging a quiz, or one question of it: a reason that fits, and an
/// optional note. Enough players' flags hide it until it is fixed.
struct FlagQuizView: View {
    /// What is flagged, to say so in the title: the question's text, or nil for the quiz.
    let question: String?
    /// The player took the quiz: every reason fits, not only offensive and spam.
    let taken: Bool
    /// Sends the flag; returns what went wrong, or nil once it is in.
    let send: @MainActor (FlagQuiz.Reason, String) async -> String?

    @Environment(\.dismiss) private var dismiss
    @State private var reason: FlagQuiz.Reason?
    @State private var note = ""
    @State private var isSending = false
    @State private var failure: String?

    private var reasons: [FlagQuiz.Reason] {
        if question != nil { return FlagQuiz.Reason.forQuestion }
        return taken ? FlagQuiz.Reason.forQuiz : FlagQuiz.Reason.forUntakenQuiz
    }

    var body: some View {
        Form {
            if let question {
                Section { Text(verbatim: question).font(.subheadline) } header: { Text("Question") }
            }
            Section {
                ForEach(reasons, id: \.self) { option in
                    Button {
                        reason = option
                    } label: {
                        HStack {
                            Text(verbatim: option.label).foregroundStyle(.primary)
                            Spacer()
                            if option == reason { Image(systemName: "checkmark").foregroundStyle(.tint) }
                        }
                        .contentShape(Rectangle())
                    }
                    .accessibilityAddTraits(option == reason ? .isSelected : [])
                }
            } header: {
                Text("What's wrong?")
            }
            Section {
                TextField("Add a note (optional)", text: $note, axis: .vertical)
                    .lineLimit(2...4)
                    .onChange(of: note) { _, value in note = WriteQuizView.cut(value, 200) }
            } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    if let failure {
                        Text(verbatim: failure).foregroundStyle(Color.negative)
                    }
                    Text("When several players flag the same thing, it's hidden until the author fixes it. Offensive content also goes to our moderators.")
                }
            }
        }
        .navigationTitle(question == nil ? Text("Flag quiz") : Text("Flag question"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.disabled(isSending)
            }
            ToolbarItem(placement: .confirmationAction) {
                if isSending {
                    ProgressView()
                } else {
                    Button("Send") {
                        guard let reason else { return }
                        Task {
                            isSending = true
                            failure = await send(reason, note)
                            isSending = false
                            if failure == nil { dismiss() }
                        }
                    }
                    .disabled(reason == nil)
                }
            }
        }
        .interactiveDismissDisabled(isSending)
    }
}
