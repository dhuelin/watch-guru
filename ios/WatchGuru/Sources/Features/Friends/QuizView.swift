import SwiftUI
import WatchGuruAPI

/// Taking one quiz: a question at a time, then the score with the right
/// answers, which the server only tells after an attempt.
struct QuizView: View {

    let quizId: Int64

    @Environment(Session.self) private var session
    @Environment(\.dismiss) private var dismiss
    @State private var state: ViewState<QuizResponse> = .loading
    @State private var answers: [Int?] = []
    @State private var current = 0
    @State private var result: QuizResultResponse?
    @State private var isBusy = false
    @State private var notice: String?
    @State private var reporting = false
    @State private var confirmingDelete = false
    @State private var confirmingBlock = false
    @State private var openTitle: Int64?
    /// What to say once the report sheet has gone: an alert raised while it
    /// is still up would never appear.
    @State private var afterReport: String?

    var body: some View {
        Group {
            switch state {
            case .loading:
                ProgressView()
            case .empty:
                FullScreenMessage(title: String(localized: "This quiz isn't available any more."), symbol: "questionmark.bubble")
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .content(let quiz), .refreshing(let quiz):
                if let result {
                    scored(quiz, result: result)
                } else {
                    asking(quiz)
                }
            }
        }
        .navigationTitle("Quiz")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let summary = state.value?.quiz, summary.mine || !summary.official {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        if summary.mine {
                            Button("Delete quiz", systemImage: "trash", role: .destructive) { confirmingDelete = true }
                        } else {
                            Button("Report", systemImage: "exclamationmark.bubble", role: .destructive) {
                                reporting = true
                            }
                            if let handle = summary.authorHandle {
                                Button("Block @\(handle)", systemImage: "hand.raised", role: .destructive) {
                                    confirmingBlock = true
                                }
                            }
                        }
                    } label: {
                        Label("More options", systemImage: "ellipsis.circle")
                    }
                    .disabled(isBusy)
                }
            }
        }
        .navigationDestination(item: $openTitle) { TitleDetailView(titleId: $0) }
        .task { if case .loading = state { await load() } }
        .sheet(isPresented: $reporting, onDismiss: {
            notice = afterReport
            afterReport = nil
        }) {
            if let summary = state.value?.quiz {
                NavigationStack {
                    ReportView(name: String(localized: "the quiz by \(summary.authorName ?? "")")) { reason, note in
                        await report(reason: reason, note: note)
                    }
                }
            }
        }
        .confirmationDialog(
            Text("Block @\(state.value?.quiz.authorHandle ?? "")"),
            isPresented: $confirmingBlock,
            titleVisibility: .visible
        ) {
            Button("Block", role: .destructive) { Task { await blockAuthor() } }
        } message: {
            Text("You won't see each other or be able to follow each other, and any follows between you end. They won't be told.")
        }
        .confirmationDialog("Delete this quiz?", isPresented: $confirmingDelete, titleVisibility: .visible) {
            Button("Delete quiz", role: .destructive) { Task { await delete() } }
        } message: {
            Text("It goes for everybody, with everybody's scores on it.")
        }
        .alert(
            Text(verbatim: notice ?? ""),
            isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })
        ) {
            Button("OK", role: .cancel) {}
        }
        .screenView(.quiz)
    }

    // MARK: - Asking

    private func header(_ summary: QuizSummaryResponse) -> some View {
        let label = HStack(spacing: 12) {
            PosterView(url: summary.posterUrl.flatMap(URL.init(string:)), title: summary.title)
                .frame(width: 48)
                .clipShape(RoundedRectangle(cornerRadius: 6))
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: summary.year.map { "\(summary.title) (\($0))" } ?? summary.title)
                    .font(.headline).lineLimit(2)
                Text(verbatim: summary.byLine)
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            Spacer()
        }
        .accessibilityElement(children: .combine)
        return Group {
            if let titleId = summary.titleId {
                Button { openTitle = titleId } label: { label.contentShape(Rectangle()) }
                    .buttonStyle(.plain)
                    .accessibilityHint(Text("Opens the title"))
            } else {
                label
            }
        }
    }

    private func asking(_ quiz: QuizResponse) -> some View {
        let count = quiz.questions.count
        let index = min(current, max(count - 1, 0))
        let question = quiz.questions[index]
        let chosen = answers.indices.contains(index) ? answers[index] : nil
        let last = index == count - 1
        return ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                header(quiz.quiz)
                ProgressView(value: Double(index + 1), total: Double(count))
                Text("Question \(index + 1) of \(count)")
                    .font(.subheadline).foregroundStyle(.secondary)
                Text(verbatim: question.text)
                    .font(.title2.weight(.semibold))
                    .accessibilityAddTraits(.isHeader)
                VStack(spacing: 8) {
                    ForEach(Array(question.options.enumerated()), id: \.offset) { option, text in
                        let selected = chosen == option
                        Button {
                            if answers.indices.contains(index) { answers[index] = option }
                        } label: {
                            HStack {
                                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                                    .foregroundStyle(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                                Text(verbatim: text).multilineTextAlignment(.leading)
                                Spacer()
                            }
                            .padding()
                            .frame(minHeight: 52)
                            .background(
                                RoundedRectangle(cornerRadius: 12)
                                    .strokeBorder(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(.quaternary),
                                                  lineWidth: selected ? 2 : 1)
                            )
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(isBusy)
                        .accessibilityAddTraits(selected ? .isSelected : [])
                    }
                }
                HStack {
                    if index > 0 {
                        Button("Back") { current = index - 1 }
                            .buttonStyle(.bordered)
                    }
                    Spacer()
                    if last {
                        Button {
                            Task { await submit() }
                        } label: {
                            if isBusy { ProgressView() } else { Text("See result") }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(isBusy || answers.contains { $0 == nil })
                    } else {
                        Button("Next") { current = index + 1 }
                            .buttonStyle(.borderedProminent)
                            .disabled(chosen == nil)
                    }
                }
                .padding(.top, 8)
            }
            .padding()
            .frame(maxWidth: 600)
            .frame(maxWidth: .infinity)
        }
    }

    // MARK: - Scored

    private func scored(_ quiz: QuizResponse, result: QuizResultResponse) -> some View {
        List {
            Section {
                VStack(spacing: 6) {
                    Text(verbatim: "\(result.score) / \(result.total)")
                        .font(.largeTitle.weight(.bold))
                        .fontDesign(.rounded)
                        .foregroundStyle(.tint)
                        .accessibilityLabel(Text("\(result.score) of \(result.total) right"))
                    Text(verdict(result)).font(.headline)
                    if !result.first {
                        Text("Only your first go counts: \(result.firstScore) of \(result.total).")
                            .font(.subheadline).foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                    }
                }
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .combine)
            }
            Section {
                ForEach(Array(quiz.questions.enumerated()), id: \.offset) { index, question in
                    let right = result.correct.indices.contains(index) ? result.correct[index] : nil
                    let mine = answers.indices.contains(index) ? answers[index] : nil
                    let ok = mine != nil && mine == right
                    HStack(alignment: .top, spacing: 10) {
                        Image(systemName: ok ? "checkmark.circle.fill" : "xmark.circle.fill")
                            .foregroundStyle(ok ? Color.positive : Color.negative)
                            .accessibilityLabel(ok ? Text("Right") : Text("Wrong"))
                        VStack(alignment: .leading, spacing: 4) {
                            Text(verbatim: question.text).font(.subheadline.weight(.semibold))
                            if !ok, let mine, question.options.indices.contains(mine) {
                                Text("Your answer: \(question.options[mine])")
                                    .font(.subheadline).foregroundStyle(.secondary)
                            }
                            if let right, question.options.indices.contains(right) {
                                Text("Right answer: \(question.options[right])").font(.subheadline)
                            }
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            Section {
                Button("Try again") {
                    self.result = nil
                    answers = Array(repeating: nil, count: quiz.questions.count)
                    current = 0
                }
                Button("Done") { dismiss() }
            }
        }
    }

    private func verdict(_ result: QuizResultResponse) -> String {
        if result.score == result.total { return String(localized: "Perfect score!") }
        if result.score * 2 >= result.total { return String(localized: "Well done.") }
        return String(localized: "Time for a rewatch?")
    }

    // MARK: - Actions

    private func load() async {
        do {
            let quiz = try await session.client.quiz(id: quizId)
            answers = Array(repeating: nil, count: quiz.questions.count)
            current = 0
            state = quiz.questions.isEmpty ? .empty : .content(quiz)
        } catch {
            state = .failed(error)
        }
    }

    private func submit() async {
        guard !isBusy, !answers.isEmpty, !answers.contains(where: { $0 == nil }) else { return }
        isBusy = true
        defer { isBusy = false }
        do {
            result = try await session.client.answerQuiz(id: quizId, answers: answers.compactMap { $0 })
        } catch {
            notice = error.socialMessage
        }
    }

    private func report(reason: ReportReason, note: String) async -> Bool {
        do {
            try await session.client.reportQuiz(id: quizId, reason: reason, note: note)
            afterReport = String(localized: "Thanks. We'll review this within 24 hours.")
            return true
        } catch {
            afterReport = error.socialMessage
            return false
        }
    }

    private func blockAuthor() async {
        guard let handle = state.value?.quiz.authorHandle else { return }
        isBusy = true
        defer { isBusy = false }
        do {
            try await session.client.block(handle: handle)
            dismiss()
        } catch {
            notice = error.socialMessage
        }
    }

    private func delete() async {
        isBusy = true
        defer { isBusy = false }
        do {
            try await session.client.deleteQuiz(id: quizId)
            dismiss()
        } catch {
            notice = error.socialMessage
        }
    }
}
