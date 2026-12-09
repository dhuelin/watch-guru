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

    let titleId: Int64
    /// Called with the new quiz's id once the server has it.
    let saved: (Int64) -> Void

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var confirmingDiscard = false
    @State private var titleName: String?
    @State private var questions: [Draft] = (0..<Self.questionsMin).map { _ in Draft() }
    @State private var isSaving = false
    @State private var showProblems = false
    @State private var failure: String?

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
    private var hasEdits: Bool { questions.contains { !$0.isBlank } }

    var body: some View {
        Form {
            Section {
                Text("3 to 15 questions, each with 2 to 4 answers. Mark the right one. Everybody in Friends can take it, so keep to the community guidelines.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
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
                                    .foregroundStyle(question.correct == option ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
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
        .navigationTitle(titleName.map { Text("Quiz: \($0)") } ?? Text("Write a quiz"))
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
                    Button("Publish") { Task { await save() } }
                }
            }
        }
        .interactiveDismissDisabled(isSaving)
        .confirmationDialog("Discard this quiz?", isPresented: $confirmingDiscard, titleVisibility: .visible) {
            Button("Discard", role: .destructive) { dismiss() }
            Button("Keep editing", role: .cancel) {}
        }
        .task { titleName = try? await session.client.title(titleId).primaryTitle }
        .alert(
            Text(verbatim: failure ?? ""),
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        .screenView(.writeQuiz)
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
            let quiz = try await session.client.createQuiz(titleId: titleId, questions: request)
            saved(quiz.quiz.id)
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
