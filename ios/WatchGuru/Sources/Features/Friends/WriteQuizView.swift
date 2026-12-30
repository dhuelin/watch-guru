import SwiftUI
import WatchGuruAPI

/// Writing a quiz: 3 to 15 multiple-choice questions, each with 2 to 4
/// answers and the right one marked. The limits are the server's, checked
/// here as well so that Publish is only sent for something it will take; the
/// word filter is only the server's.
struct WriteQuizView: View {

    static let questionsMin = 3
    static let questionsMax = 15
    static let optionsMin = 2
    static let optionsMax = 4
    static let questionMax = 200
    static let optionMax = 80

    /// The title a new quiz is about; nil when editing.
    let titleId: Int64?
    /// The quiz being changed; nil when writing a new one.
    let quizId: Int64?
    /// Called with the quiz's id once the server has it.
    let saved: (Int64) -> Void

    init(titleId: Int64, saved: @escaping (Int64) -> Void) {
        self.titleId = titleId
        self.quizId = nil
        self.saved = saved
    }

    /// Changing one of the caller's own quizzes (#151).
    init(editing quizId: Int64, saved: @escaping (Int64) -> Void) {
        self.titleId = nil
        self.quizId = quizId
        self.saved = saved
    }

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var confirmingDiscard = false
    @State private var titleName: String?
    @State private var questions: [Draft] = (0..<Self.questionsMin).map { _ in Draft() }
    @State private var isSaving = false
    @State private var showProblems = false
    @State private var failure: String?
    @State private var difficulty: QuizLevel = .medium
    /// Seasons 1 to this; nil for the whole series.
    @State private var upToSeason: Int?
    /// The series' seasons, to choose from; nil for a film.
    @State private var seasons: Int?
    /// Editing: the quiz has been loaded into the form.
    @State private var loaded = false
    /// Editing: the form as loaded, to tell whether anything changed.
    @State private var original: [String] = []

    struct Draft: Identifiable {
        let id = UUID()
        var text = ""
        var options = ["", ""]
        var correct = 0

        var problem: LocalizedStringKey? {
            if text.trimmingCharacters(in: .whitespaces).isEmpty { return "Write the question." }
            if options.contains(where: { $0.trimmingCharacters(in: .whitespaces).isEmpty }) {
                return "Fill in every answer, or remove the empty ones."
            }
            // As the server compares them: spaces collapsed, case ignored.
            let distinct = Set(options.map {
                $0.split(whereSeparator: \.isWhitespace).joined(separator: " ").lowercased()
            })
            if distinct.count < options.count { return "The answers must differ." }
            return nil
        }

        /// Nothing typed yet.
        var isBlank: Bool {
            text.trimmingCharacters(in: .whitespaces).isEmpty
                && options.allSatisfy { $0.trimmingCharacters(in: .whitespaces).isEmpty }
        }
    }

    /// Whether leaving would throw something away.
    private var hasEdits: Bool {
        quizId != nil ? loaded && snapshot != original : questions.contains { !$0.isBlank }
    }

    /// Everything the form holds, as plain values to compare.
    private var snapshot: [String] {
        [difficulty.rawValue, upToSeason.map(String.init) ?? "-"]
            + questions.map { "\($0.text)|\($0.options.joined(separator: "|"))|\($0.correct)" }
    }

    var body: some View {
        Form {
            Section {
                Text("3 to 15 questions, each with 2 to 4 answers. Mark the right one. Everybody in Friends can take it, so keep to the community guidelines.")
                    .font(.subheadline)
                    .foregroundStyle(Color.textSecondary)
            }
            Section {
                Picker("Difficulty", selection: $difficulty) {
                    ForEach(QuizLevel.allCases) { Text(verbatim: $0.label).tag($0) }
                }
                .pickerStyle(.segmented)
                if let seasons {
                    Picker("Covers", selection: $upToSeason) {
                        Text("The whole series").tag(Int?.none)
                        ForEach(1...max(seasons, upToSeason ?? 1), id: \.self) { season in
                            if season == 1 {
                                Text("Season 1 only").tag(Optional(season))
                            } else {
                                Text("Seasons 1–\(season)").tag(Optional(season))
                            }
                        }
                    }
                }
            } header: {
                Text("About this quiz")
            } footer: {
                if seasons != nil {
                    Text("Players who haven't watched that far are warned about spoilers first.")
                }
            }
            ForEach($questions) { $question in
                let number = (questions.firstIndex { $0.id == question.id } ?? 0) + 1
                Section {
                    TextField("Question", text: $question.text, axis: .vertical)
                        .onChange(of: question.text) { _, value in question.text = Self.cut(value, Self.questionMax) }
                    ForEach(question.options.indices, id: \.self) { option in
                        HStack {
                            Button {
                                question.correct = option
                            } label: {
                                Image(systemName: question.correct == option ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(question.correct == option ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.textSecondary))
                                    .frame(minWidth: 44, minHeight: 44)
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel(Text("Answer \(option + 1) is right"))
                            .accessibilityAddTraits(question.correct == option ? .isSelected : [])
                            TextField(String(localized: "Answer \(option + 1)"), text: Binding(
                                get: { question.options.indices.contains(option) ? question.options[option] : "" },
                                set: { value in
                                    if question.options.indices.contains(option) {
                                        question.options[option] = Self.cut(value, Self.optionMax)
                                    }
                                }
                            ))
                            if question.options.count > Self.optionsMin {
                                Button {
                                    remove(option: option, from: &question)
                                } label: {
                                    Image(systemName: "minus.circle").frame(minWidth: 44, minHeight: 44)
                                }
                                .buttonStyle(.borderless)
                                .foregroundStyle(Color.negative)
                                .accessibilityLabel(Text("Remove answer \(option + 1)"))
                            }
                        }
                    }
                    if question.options.count < Self.optionsMax {
                        Button("Add answer", systemImage: "plus") { question.options.append("") }
                    }
                    if questions.count > Self.questionsMin {
                        Button("Remove question \(number)", systemImage: "trash", role: .destructive) {
                            questions.removeAll { $0.id == question.id }
                        }
                    }
                } header: {
                    Text("Question \(number)")
                } footer: {
                    if showProblems, let problem = question.problem {
                        Text(problem).foregroundStyle(Color.negative)
                    } else {
                        Text("Select the circle beside the right answer.")
                    }
                }
            }
            if questions.count < Self.questionsMax {
                Section {
                    Button("Add question", systemImage: "plus") { questions.append(Draft()) }
                }
            }
        }
        .disabled(isSaving)
        .navigationTitle(titleName.map { Text("Quiz: \($0)") } ?? (quizId == nil ? Text("Write a quiz") : Text("Edit quiz")))
        .navigationBarTitleDisplayMode(.inline)
        // A half-written quiz is not thrown away by a stray Back.
        .navigationBarBackButtonHidden(hasEdits)
        .toolbar {
            if hasEdits {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { confirmingDiscard = true }
                        .disabled(isSaving)
                }
            }
            ToolbarItem(placement: .confirmationAction) {
                if isSaving {
                    ProgressView()
                } else {
                    Button(quizId == nil ? LocalizedStringKey("Publish") : LocalizedStringKey("Save")) {
                        Task { await save() }
                    }
                    .disabled(quizId != nil && !loaded)
                }
            }
        }
        .interactiveDismissDisabled(isSaving)
        .confirmationDialog(quizId == nil ? Text("Discard this quiz?") : Text("Discard your changes?"),
                            isPresented: $confirmingDiscard, titleVisibility: .visible) {
            Button("Discard", role: .destructive) { dismiss() }
            Button("Keep editing", role: .cancel) {}
        }
        .task { await load() }
        .alert(
            Text(verbatim: failure ?? ""),
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        .screenView(.writeQuiz)
    }

    private func load() async {
        var titleToLoad = titleId
        if let quizId, !loaded {
            do {
                let quiz = try await session.client.quiz(id: quizId)
                questions = quiz.questions.map {
                    Draft(text: $0.text, options: $0.options, correct: $0.correct ?? 0)
                }
                difficulty = quiz.quiz.level
                upToSeason = quiz.quiz.upToSeason
                titleName = quiz.quiz.title
                titleToLoad = quiz.quiz.titleId
                original = snapshot
                loaded = true
            } catch {
                failure = error.socialMessage
                return
            }
        }
        guard let titleToLoad, let title = try? await session.client.title(titleToLoad) else { return }
        titleName = title.primaryTitle
        if title.titleType == .tvSeries {
            seasons = max(title.numberOfSeasons ?? 1, 1)
        }
    }

    private func remove(option: Int, from question: inout Draft) {
        guard question.options.count > Self.optionsMin, question.options.indices.contains(option) else { return }
        question.options.remove(at: option)
        if question.correct == option {
            question.correct = 0
        } else if question.correct > option {
            question.correct -= 1
        }
    }

    private func save() async {
        showProblems = true
        guard !isSaving, questions.allSatisfy({ $0.problem == nil }) else { return }
        isSaving = true
        defer { isSaving = false }
        let request = questions.map {
            QuizQuestion(
                correct: $0.correct,
                options: $0.options.map { $0.trimmingCharacters(in: .whitespaces) },
                text: $0.text.trimmingCharacters(in: .whitespacesAndNewlines)
            )
        }
        do {
            if let quizId {
                let quiz = try await session.client.updateQuiz(
                    id: quizId, questions: request, difficulty: difficulty, upToSeason: upToSeason
                )
                saved(quiz.quiz.id)
            } else if let titleId {
                let quiz = try await session.client.createQuiz(
                    titleId: titleId, questions: request, difficulty: difficulty, upToSeason: upToSeason
                )
                saved(quiz.quiz.id)
            }
        } catch {
            failure = error.socialMessage
        }
    }

    /// At most `max` Unicode scalars, as the server counts, cut only between
    /// characters, and on one line.
    static func cut(_ value: String, _ max: Int) -> String {
        let flat = value.replacingOccurrences(of: "\n", with: " ")
        guard flat.unicodeScalars.count > max else { return flat }
        var cut = ""
        for character in flat {
            if cut.unicodeScalars.count + character.unicodeScalars.count > max { break }
            cut.append(character)
        }
        return cut
    }
}
