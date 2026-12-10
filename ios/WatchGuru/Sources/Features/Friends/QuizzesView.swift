import SwiftUI
import WatchGuruAPI

/// Where a quiz link leads: a quiz to take, the quizzes about a title, or
/// writing one. One value, so a screen needs one navigation destination, and
/// a saved quiz can take the editor's place.
enum QuizRoute: Hashable, Identifiable {
    case quiz(Int64)
    case list(titleId: Int64)
    case write(titleId: Int64)
    case edit(quizId: Int64)

    var id: Self { self }
}

/// The view a [QuizRoute] leads to.
struct QuizDestination: View {
    @Binding var route: QuizRoute?
    let value: QuizRoute

    var body: some View {
        switch value {
        case .quiz(let id):
            QuizView(quizId: id)
        case .list(let titleId):
            QuizListView(titleId: titleId)
        case .write(let titleId):
            // The quiz in place of the editor, so Back from it does not
            // return to a form that has already been sent.
            WriteQuizView(titleId: titleId) { route = .quiz($0) }
        case .edit(let quizId):
            // Back to the quiz it came from, which loads it again.
            WriteQuizView(editing: quizId) { _ in route = nil }
        }
    }
}

/// Quizzes to take, Watch Guru's own first: all of them from Friends, or the
/// ones about one title, with a way to write one.
struct QuizListView: View {

    /// The title the list is about; nil for all of them.
    var titleId: Int64?

    @Environment(Session.self) private var session
    @State private var state: ViewState<[QuizSummaryResponse]> = .loading
    @State private var nextPage = 0
    @State private var exhausted = false
    @State private var canWrite = false
    @State private var route: QuizRoute?
    @State private var sort: QuizControllerAPI.Sort_listQuizzes = .top
    @State private var level: QuizLevel?

    private static let pageSize = 30

    var body: some View {
        Group {
            switch state {
            case .loading:
                ProgressView()
            case .failed(let failure):
                SocialFailureView(failure: failure) { Task { await load() } }
            case .empty:
                ContentUnavailableView {
                    Label("No quizzes yet", systemImage: "questionmark.bubble")
                } description: {
                    if level != nil {
                        Text("No quizzes of this difficulty.")
                    } else if titleId != nil, canWrite {
                        Text("No quizzes about this title yet. Write the first one.")
                    }
                } actions: {
                    if let titleId, canWrite {
                        Button("Write a quiz") { route = .write(titleId: titleId) }
                            .buttonStyle(.borderedProminent)
                    }
                }
            case .content(let items), .refreshing(let items):
                List {
                    ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                        Button { route = .quiz(item.id) } label: {
                            QuizRow(item: item, showTitle: titleId == nil)
                        }
                        .buttonStyle(.plain)
                        .onAppear {
                            if index >= items.count - 5 { Task { await loadMore() } }
                        }
                    }
                }
                .pullToRefresh { await load() }
            }
        }
        .navigationTitle("Quizzes")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if titleId != nil {
                ToolbarItem(placement: .topBarTrailing) { sortMenu }
            }
            if let titleId, canWrite, state.value?.isEmpty == false {
                ToolbarItem(placement: .primaryAction) {
                    Button { route = .write(titleId: titleId) } label: {
                        Label("Write a quiz", systemImage: "square.and.pencil")
                    }
                }
            }
        }
        .navigationDestination(item: $route) { QuizDestination(route: $route, value: $0) }
        // Again on coming back, so a score just taken shows.
        .onAppear { Task { await load() } }
        .onChange(of: sort) { Task { await load() } }
        .onChange(of: level) { Task { await load() } }
        .screenView(.quizzes)
    }

    /// Order and difficulty, as on Sporcle or Kahoot: best rated first by default.
    private var sortMenu: some View {
        Menu {
            Picker("Sort by", selection: $sort) {
                Text("Top rated").tag(QuizControllerAPI.Sort_listQuizzes.top)
                Text("Most played").tag(QuizControllerAPI.Sort_listQuizzes.popular)
                Text("Newest").tag(QuizControllerAPI.Sort_listQuizzes.new)
            }
            Picker("Difficulty", selection: $level) {
                Text("Any difficulty").tag(QuizLevel?.none)
                ForEach(QuizLevel.allCases) { Text(verbatim: $0.label).tag(Optional($0)) }
            }
        } label: {
            Label("Sort and filter", systemImage: level == nil
                ? "line.3.horizontal.decrease.circle" : "line.3.horizontal.decrease.circle.fill")
        }
    }

    private func load() async {
        if let own = try? await session.client.recentSocialStatus().profile {
            canWrite = own.guidelinesAccepted && !own.hidden && own.visibility != .onlyMe
        }
        do {
            let page = try await session.client.quizzes(
                titleId: titleId, page: 0, sort: titleId == nil ? nil : sort, difficulty: level
            )
            nextPage = 1
            exhausted = page.count < Self.pageSize
            state = page.isEmpty ? .empty : .content(page)
        } catch {
            if state.value == nil { state = .failed(error) }
        }
    }

    private func loadMore() async {
        guard let shown = state.value, !exhausted else { return }
        exhausted = true
        guard let page = try? await session.client.quizzes(
            titleId: titleId, page: nextPage, sort: titleId == nil ? nil : sort, difficulty: level
        ) else {
            exhausted = false
            return
        }
        nextPage += 1
        exhausted = page.count < Self.pageSize
        guard let current = state.value else { return }
        state = .content(current + page.filter { new in !shown.contains { $0.id == new.id } })
    }
}

/// One quiz: what it is about, who wrote it, how people did, and the
/// caller's own first score once they have one.
struct QuizRow: View {
    let item: QuizSummaryResponse
    let showTitle: Bool

    var body: some View {
        HStack(spacing: 12) {
            if showTitle {
                PosterView(url: item.posterUrl.flatMap(URL.init(string:)), title: item.title)
                    .frame(width: 40)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
            } else {
                Image(systemName: "questionmark.bubble")
                    .foregroundStyle(.tint)
                    .frame(width: 28)
            }
            VStack(alignment: .leading, spacing: 2) {
                if showTitle {
                    Text(verbatim: item.year.map { "\(item.title) (\($0))" } ?? item.title).lineLimit(2)
                    Text(verbatim: "\(byLine) · \(details)").font(.footnote).foregroundStyle(.secondary).lineLimit(2)
                } else {
                    Text(verbatim: byLine).lineLimit(1)
                    Text(verbatim: details).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
                }
                HStack(spacing: 6) {
                    DifficultyPill(level: item.playerLevel ?? item.level)
                    StarsSummary(average: item.averageStars, count: item.ratingCount)
                    if let scope = item.seasonScope {
                        Text(verbatim: scope).font(.caption).foregroundStyle(.secondary)
                    }
                    if item.spoilerRisk {
                        Label("Spoilers", systemImage: "eye.trianglebadge.exclamationmark")
                            .font(.caption).foregroundStyle(Color.caution)
                    }
                    if item.hidden {
                        Label("Hidden", systemImage: "eye.slash").font(.caption).foregroundStyle(Color.negative)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let score = item.yourScore {
                Text("You: \(score)/\(item.yourTotal ?? item.questionCount)")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.tint)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }

    private var byLine: String { item.byLine }

    private var details: String {
        var parts = [item.questionCount == 1
            ? String(localized: "1 question")
            : String(localized: "\(item.questionCount) questions")]
        if item.takers > 0 {
            parts.append(item.takers == 1 ? String(localized: "1 player") : String(localized: "\(item.takers) players"))
        }
        if let average = item.averagePercent {
            let percent = (Double(average) / 100).formatted(.percent.precision(.fractionLength(0)))
            parts.append(String(localized: "average \(percent)"))
        }
        return parts.joined(separator: " · ")
    }
}

extension QuizSummaryResponse {
    /// "Watch Guru quiz", or "by Name (@handle)": the handle too, since a
    /// name alone can be anybody's.
    var byLine: String {
        if official { return String(localized: "Watch Guru quiz") }
        let name = authorName ?? ""
        let handle = authorHandle ?? ""
        return String(localized: "by \(name) (@\(handle))")
    }
}

/// The title detail's quizzes: the first few about this title, and a way to
/// write one. The detail screen loads them and leaves this out when there are
/// none and the caller cannot write one: the rest of the screen matters more.
struct TitleQuizzesSection: View {
    let titleId: Int64
    let quizzes: [QuizSummaryResponse]
    let canWrite: Bool
    let open: (QuizRoute) -> Void

    private static let shown = 3

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Quizzes").font(.headline).accessibilityAddTraits(.isHeader)
            if quizzes.isEmpty {
                Text("No quizzes about this title yet.")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            ForEach(quizzes.prefix(Self.shown), id: \.id) { quiz in
                Button { open(.quiz(quiz.id)) } label: {
                    QuizRow(item: quiz, showTitle: false)
                        .frame(minHeight: 44)
                }
                .buttonStyle(.plain)
            }
            HStack {
                if canWrite {
                    Button { open(.write(titleId: titleId)) } label: {
                        Label("Write a quiz", systemImage: "square.and.pencil")
                    }
                    .buttonStyle(.bordered)
                }
                Spacer()
                if quizzes.count > Self.shown {
                    Button("All quizzes") { open(.list(titleId: titleId)) }
                }
            }
        }
    }
}
