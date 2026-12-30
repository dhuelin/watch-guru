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
    @State private var flagging: FlagTarget?
    @State private var confirmingDelete = false
    @State private var confirmingBlock = false
    @State private var openTitle: Int64?
    @State private var editing: QuizRoute?
    /// The player chose to go on although the quiz goes further than they watched.
    @State private var spoilersAccepted = false
    /// What to say once the flag sheet has gone: an alert raised while it
    /// is still up would never appear.
    @State private var afterFlag: String?

    /// What a flag is about: the whole quiz, or one question of it.
    enum FlagTarget: Identifiable {
        case quiz
        case question(id: Int64, text: String)

        var id: Int64 { questionId ?? -1 }

        var questionId: Int64? {
            if case .question(let id, _) = self { return id }
            return nil
        }
    }

    /// The questions to answer: those players' flags have hidden are left
    /// out, also for the author, who answers what players see.
    private func playable(_ quiz: QuizResponse) -> [QuizQuestionResponse] {
        quiz.questions.filter { $0.hidden != true }
    }

    var body: some View {
        Group {
            switch state {
            case .loading:
                FormSkeleton()
            case .empty:
                FullScreenMessage(title: String(localized: "This quiz isn't available any more."), symbol: "questionmark.bubble")
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .content(let quiz), .refreshing(let quiz):
                if let result {
                    scored(quiz, result: result)
                } else if quiz.quiz.spoilerRisk, !quiz.quiz.mine, !spoilersAccepted, quiz.quiz.yourScore == nil {
                    spoilerGate(quiz.quiz)
                } else if playable(quiz).isEmpty {
                    FullScreenMessage(title: String(localized: "This quiz isn't available any more."), symbol: "questionmark.bubble")
                } else {
                    asking(quiz)
                }
            }
        }
        .navigationTitle("Quiz")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let summary = state.value?.quiz {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        if summary.mine {
                            Button("Edit quiz", systemImage: "pencil") { editing = .edit(quizId: summary.id) }
                            Button("Delete quiz", systemImage: "trash", role: .destructive) { confirmingDelete = true }
                        } else {
                            Button("Flag quiz", systemImage: "flag", role: .destructive) {
                                flagging = .quiz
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
        .navigationDestination(item: $editing) { QuizDestination(route: $editing, value: $0) }
        .task { if case .loading = state { await load() } }
        // Back from editing: the quiz as it is now.
        .onChange(of: editing) { _, now in if now == nil { Task { await load() } } }
        .sheet(item: $flagging, onDismiss: {
            notice = afterFlag
            afterFlag = nil
        }) { target in
            NavigationStack {
                FlagQuizView(question: {
                    if case .question(_, let text) = target { return text }
                    return nil
                }(), taken: state.value?.quiz.yourScore != nil || result != nil) { reason, note in
                    await flag(target, reason: reason, note: note)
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
                    .font(.subheadline).foregroundStyle(Color.textSecondary)
                HStack(spacing: 6) {
                    DifficultyPill(level: summary.playerLevel ?? summary.level)
                    StarsSummary(average: summary.averageStars, count: summary.ratingCount)
                    if let scope = summary.seasonScope {
                        Text(verbatim: scope).font(.caption).foregroundStyle(Color.textSecondary)
                    }
                }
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

    /// Before a quiz that goes further than the player has watched: say so, and let them choose.
    private func spoilerGate(_ summary: QuizSummaryResponse) -> some View {
        ScrollView {
            VStack(spacing: 16) {
                header(summary)
                Image(systemName: "eye.trianglebadge.exclamationmark")
                    .font(.system(size: 48))
                    .foregroundStyle(Color.caution)
                    .accessibilityHidden(true)
                Text("Spoiler warning").font(.title2.weight(.semibold))
                Group {
                    if let season = summary.upToSeason {
                        Text("This quiz goes up to season \(season), and you haven't watched that far yet.")
                    } else {
                        Text("This quiz covers the whole title, and you haven't finished it yet.")
                    }
                }
                .multilineTextAlignment(.center)
                .foregroundStyle(Color.textSecondary)
                Button("Play anyway") { spoilersAccepted = true }
                    .prominentAction()
                Button("Not now") { dismiss() }
            }
            .padding()
            .frame(maxWidth: 600)
            .frame(maxWidth: .infinity)
        }
    }

    /// For the author: what players flagged, so it can be fixed.
    @ViewBuilder
    private func authorNotice(_ quiz: QuizResponse) -> some View {
        let flagged = quiz.questions.filter { ($0.flagCount ?? 0) > 0 }
        let hiddenCount = quiz.questions.filter { $0.hidden == true }.count
        if quiz.quiz.mine, quiz.quiz.hidden || !flagged.isEmpty || !(quiz.quizFlags ?? []).isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                Label(quiz.quiz.hidden ? LocalizedStringKey("Hidden from players")
                      : LocalizedStringKey("Players flagged this quiz"), systemImage: "flag.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.caution)
                ForEach(quiz.questions.indices, id: \.self) { index in
                    let question = quiz.questions[index]
                    if let count = question.flagCount, count > 0 {
                        let reason = question.flagReason.flatMap { FlagQuiz.Reason(rawValue: $0.rawValue) }?.label ?? ""
                        Text("Question \(index + 1): \(reason) (\(count))").font(.footnote)
                    }
                }
                ForEach(quiz.quizFlags ?? [], id: \.reason) { flag in
                    let reason = FlagQuiz.Reason(rawValue: flag.reason.rawValue)?.label ?? ""
                    Text("Whole quiz: \(reason) (\(flag.count))").font(.footnote)
                }
                if hiddenCount > 0 {
                    Text("Hidden questions are left out until you change them.")
                        .font(.footnote).foregroundStyle(Color.textSecondary)
                }
                Button("Edit quiz") { editing = .edit(quizId: quiz.quiz.id) }
                    .buttonStyle(.bordered)
            }
            .padding()
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.caution.opacity(0.1), in: RoundedRectangle(cornerRadius: 12))
        }
    }

    private func asking(_ quiz: QuizResponse) -> some View {
        let questions = playable(quiz)
        let count = questions.count
        let index = min(current, max(count - 1, 0))
        let question = questions[index]
        let chosen = answers.indices.contains(index) ? answers[index] : nil
        let last = index == count - 1
        return ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                header(quiz.quiz)
                authorNotice(quiz)
                ProgressView(value: Double(index + 1), total: Double(count))
                Text("Question \(index + 1) of \(count)")
                    .font(.subheadline).foregroundStyle(Color.textSecondary)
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
                                    .foregroundStyle(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.textSecondary))
                                Text(verbatim: text).multilineTextAlignment(.leading)
                                Spacer()
                            }
                            .padding()
                            .frame(minHeight: 52)
                            .background(
                                RoundedRectangle(cornerRadius: 12)
                                    .strokeBorder(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.controlOutline),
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
                        .prominentAction()
                        .disabled(isBusy || answers.contains { $0 == nil })
                    } else {
                        Button("Next") { current = index + 1 }
                            .prominentAction()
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
                            .font(.subheadline).foregroundStyle(Color.textSecondary)
                            .multilineTextAlignment(.center)
                    }
                }
                .frame(maxWidth: .infinity)
                .accessibilityElement(children: .combine)
            }
            if !quiz.quiz.mine {
                RateQuizSection(
                    quizId: quiz.quiz.id,
                    initialStars: quiz.quiz.yourStars,
                    initialLevel: quiz.quiz.yourLevel
                ) { card in
                    state = .content(QuizResponse(questions: quiz.questions, quiz: card, quizFlags: quiz.quizFlags))
                }
            }
            Section {
                ForEach(Array(playable(quiz).enumerated()), id: \.offset) { index, question in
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
                                    .font(.subheadline).foregroundStyle(Color.textSecondary)
                            }
                            if let right, question.options.indices.contains(right) {
                                Text("Right answer: \(question.options[right])").font(.subheadline)
                            }
                        }
                        Spacer(minLength: 0)
                        if !quiz.quiz.mine {
                            Button {
                                flagging = .question(id: question.id, text: question.text)
                            } label: {
                                Image(systemName: "flag").frame(minWidth: 44, minHeight: 44)
                            }
                            .buttonStyle(.borderless)
                            .foregroundStyle(Color.textSecondary)
                            .accessibilityLabel(Text("Flag question \(index + 1)"))
                        }
                    }
                }
            } footer: {
                if !quiz.quiz.mine {
                    Text("Is an answer wrong? Flag the question so the author can fix it.")
                }
            }
            Section {
                Button("Try again") {
                    self.result = nil
                    answers = Array(repeating: nil, count: playable(quiz).count)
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
            answers = Array(repeating: nil, count: playable(quiz).count)
            current = 0
            result = nil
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

    /// Sends a flag; what went wrong is shown in the sheet, the thanks after it closes.
    private func flag(_ target: FlagTarget, reason: FlagQuiz.Reason, note: String) async -> String? {
        do {
            try await session.client.flagQuiz(id: quizId, questionId: target.questionId, reason: reason, note: note)
            afterFlag = String(localized: "Thanks for the flag. It helps keep quizzes right.")
            return nil
        } catch {
            return error.socialMessage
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
