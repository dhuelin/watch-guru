import SwiftUI
import UniformTypeIdentifiers
import WatchGuruAPI

/// Where a file comes from, for the steps that lead to it. Only words: the
/// format is worked out from the file, whatever was tapped on the way here.
enum ImportSource {
    case tvTime, letterboxd
    /// IMDb, Netflix, TodoMovies or Watch Guru's own file.
    case other
}

/// Bringing an existing history in from a file.
///
/// The screen is built around one refusal: it will not write anything the user
/// has not looked at. A file becomes a list they can argue with, and only what
/// survives that is sent. Matched rows start selected, because agreeing with
/// four hundred correct rows one at a time is not a review but a chore;
/// ambiguous ones start unselected, because the app guessing on somebody's
/// behalf is the failure this two-step shape exists to avoid.
struct ImportView: View {

    /// Inside a sheet, which closes as a whole on the way to the Library;
    /// elsewhere this screen steps back first, so that its own tab does not
    /// come back to a finished import.
    var inSheet = false
    /// The app somebody said they come from; nil shows every source.
    var source: ImportSource?

    @Environment(Session.self) private var session
    @Environment(\.openLibrary) private var openLibrary
    @Environment(\.dismiss) private var dismiss
    @State private var model: ImportModel?
    @State private var picking = false
    /// The file being read and matched, for as long as this screen is there.
    /// Made when it is needed: a default value would also be held by the link
    /// that leads here, and outlive the screen.
    @State private var reading: ScreenWork?

    var body: some View {
        Group {
            if let model {
                content(model: model)
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Import")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            if model == nil {
                let created = ImportModel(client: session.client)
                created.onCommitted = { [session] in session.watchRevision += 1 }
                model = created
            }
        }
        .fileImporter(
            isPresented: $picking,
            allowedContentTypes: Self.readableTypes,
            allowsMultipleSelection: false
        ) { result in
            guard case .success(let urls) = result, let url = urls.first, let model else { return }
            let work = reading ?? ScreenWork()
            reading = work
            work.run { await model.fileChosen(url) }
        }
        .alert("Import stopped", isPresented: Binding(
            get: { model?.failureMessage != nil },
            set: { if !$0 { model?.failureMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(model?.failureMessage ?? "")
        }
        .screenView(.importHistory)
    }

    /// What the picker will let through.
    ///
    /// `.data` is last and deliberate: several providers hand back a `.csv`
    /// with no better type than that, and a picker greying out the file
    /// somebody just downloaded is a dead end with no explanation.
    private static let readableTypes: [UTType] = [.commaSeparatedText, .json, .zip, .plainText, .text, .data]

    @ViewBuilder
    private func content(model: ImportModel) -> some View {
        switch model.stage {
        case .choosing:
            chooseFile
        case .reading:
            busy("Reading the file…")
        case .matching(let done, let total):
            // A TV Time export is hundreds of titles, matched a batch at a
            // time, and a moving count says it has not stalled. It stands
            // still while the server is busy (RetryAfter).
            busy("Matching titles… \(done) of \(total)", done: done, total: total)
        case .committing:
            if let progress = model.commitProgress, progress.total > ImportModel.commitSlice {
                busy("Importing… \(progress.done) of \(progress.total)", done: progress.done, total: progress.total)
            } else {
                busy("Importing…")
            }
        case .previewing(let preview):
            PreviewList(preview: preview, model: model)
        case .finished(let result):
            finished(result: result, model: model)
        }
    }

    private var chooseFile: some View {
        List {
            Section {
                Text("Bring in what you have already watched. Nothing is added to your library until you have seen what the file contains and said yes.")
                Button("Choose a file") { picking = true }
            }
            switch source {
            case .tvTime:
                Section("How to get the file") {
                    step(1, "TV Time has closed. Look for the file you saved before: the ZIP from TV Time, or the two files from TV Time Out.")
                    step(2, "Choose the ZIP as it is; films and series are both in it. If it asks for a password, unpack it first and choose a file from it.")
                    step(3, "With TV Time Out, import tvtime-movies first, then tvtime-series.")
                }
            case .letterboxd:
                Section("How to get the file") {
                    step(1, "Sign in on letterboxd.com in a browser and open Settings.")
                    step(2, "Choose “Export your data” and save the ZIP.")
                    step(3, "Come back here and choose the ZIP as it is.")
                    site("letterboxd.com", "https://letterboxd.com/settings/")
                }
            case .other, nil:
                Section {
                    if source == nil {
                        origin("TV Time", "The ZIP that TV Time gave out, or tvtime-movies and tvtime-series from TV Time Out.")
                        origin("Letterboxd", "Settings on letterboxd.com, “Export your data”. The ZIP as it is.")
                    }
                    origin("IMDb", "Open your ratings, the Watchlist or a list on imdb.com and choose “Export”.") // not copy: the name
                    origin("Netflix", "Account › Profiles on netflix.com, your profile, “Viewing activity”, then “Download all” at the bottom.") // not copy: the name
                    origin("TodoMovies", "The backup file, which ends in .todomovieslist.")
                    origin("Watch Guru", "A CSV file in Watch Guru's own format.")
                } header: {
                    Text("Files this reads")
                } footer: {
                    Text("The format is worked out from the file, so there is nothing to pick.")
                }
            }
        }
    }

    private func step(_ number: Int, _ text: LocalizedStringKey) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(verbatim: "\(number).")
                .monospacedDigit()
                .foregroundStyle(Color.textSecondary)
            Text(text)
        }
        .accessibilityElement(children: .combine)
    }

    /// One source with where its file comes from. The names are the services'
    /// own and stay as they are in every language.
    private func origin(_ name: String, _ text: LocalizedStringKey) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: name)
            Text(text)
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private func site(_ name: String, _ address: String) -> some View {
        if let url = URL(string: address) {
            Link("Open \(name)", destination: url)
        }
    }

    private func busy(_ message: LocalizedStringKey, done: Int = 0, total: Int = 0) -> some View {
        VStack(spacing: 16) {
            if total > 0 {
                ProgressView(value: Double(min(done, total)), total: Double(total))
                    .animation(.default, value: done)
                    .frame(maxWidth: 280)
            } else {
                ProgressView()
            }
            Text(message)
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
                .monospacedDigit()
        }
        .padding(.horizontal, 32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func finished(result: ImportResultResponse, model: ImportModel) -> some View {
        List {
            Section {
                Text("\(result.imported) added, \(result.skipped) already there.")
                if result.failed > 0 {
                    Text("\(result.failed) could not be written.")
                        .foregroundStyle(Color.negative)
                }
            } header: {
                Text("Imported")
            }
            // Not when nothing in the file was, or is now, in the library.
            if let openLibrary, result.imported + result.skipped > 0 {
                Section {
                    Button {
                        if !inSheet { dismiss() }
                        openLibrary()
                    } label: {
                        Text("See your library").frame(maxWidth: .infinity)
                    }
                    .prominentAction()
                    .controlSize(.large)
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                }
            }
            if result.imported > 0, session.notifications.isOffered {
                Section {
                    NotificationAskCard()
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                }
            }
            if !result.problems.isEmpty {
                Section("Rows that could not be read") {
                    ForEach(result.problems, id: \.self) { problem in
                        Text(problem)
                            .font(.footnote)
                            .foregroundStyle(Color.textSecondary)
                    }
                }
            }
            Section {
                Button("Import another file") { model.startOver() }
            }
        }
        .offersNotifications(when: result.imported > 0)
    }
}

/// The file, as a summary and one button.
///
/// Nobody wants to read ten thousand episode rows to agree with them, so what
/// matched is counted rather than listed, and the list sits behind a tap for
/// the rare wrong match. Only what needs the reader is shown open: a choice
/// between titles. What was not found is counted, with the details a tap away.
private struct PreviewList: View {

    let preview: ImportPreviewResponse
    let model: ImportModel

    /// Split once: a TV Time preview is ten thousand rows, and filtering them
    /// three times on every redraw is a visible stutter.
    private let matched: [ImportRowResponse]
    private let ambiguous: [ImportRowResponse]
    private let unmatched: [ImportRowResponse]

    @State private var showingMatched = false
    @State private var showingUnmatched = false

    init(preview: ImportPreviewResponse, model: ImportModel) {
        self.preview = preview
        self.model = model
        var matched: [ImportRowResponse] = []
        var ambiguous: [ImportRowResponse] = []
        var unmatched: [ImportRowResponse] = []
        for row in preview.rows {
            switch row.status {
            case .matched: matched.append(row)
            case .ambiguous: ambiguous.append(row)
            case .unmatched, .unknownDefaultOpenApi: unmatched.append(row)
            }
        }
        self.matched = matched
        self.ambiguous = ambiguous
        self.unmatched = unmatched
    }

    var body: some View {
        VStack(spacing: 0) {
            List {
                Section {
                    Text(Self.sourceDescription(preview.source))
                    if preview.alreadyImported > 0 {
                        Text("\(preview.alreadyImported) already imported. These are skipped.")
                            .font(.footnote)
                            .foregroundStyle(Color.textSecondary)
                    }
                }

                if !preview.warnings.isEmpty {
                    notes("Worth knowing about this file", preview.warnings)
                }

                if preview.rows.isEmpty {
                    Section {
                        Text("Nothing in this file could be read as a watch history.")
                    }
                }

                if !ambiguous.isEmpty {
                    Section {
                        ForEach(ambiguous, id: \.sourceRef) { row in
                            AmbiguousRow(row: row, model: model)
                        }
                    } header: {
                        Text("Needs a choice")
                    } footer: {
                        Text("More than one title matches. Pick the right one, or leave it out.")
                    }
                }

                if !matched.isEmpty {
                    Section("Ready to import") {
                        // Every selected row, including a choice made above.
                        let summary = model.summary(of: preview.rows)
                        if summary.isEmpty {
                            Text("Nothing selected").foregroundStyle(Color.textSecondary)
                        }
                        if summary.episodes > 0 {
                            LabeledContent("Episodes", value: summary.episodes.formatted())
                            LabeledContent("Across series", value: summary.shows.formatted())
                        }
                        if summary.titles > 0 {
                            LabeledContent("Titles", value: summary.titles.formatted())
                        }
                        if summary.watchlist > 0 {
                            LabeledContent("For your Watchlist", value: summary.watchlist.formatted())
                        }
                        if summary.lists > 0 {
                            LabeledContent("For your lists", value: summary.lists.formatted())
                        }
                        Button(showingMatched ? "Hide the list" : "Review the list (\(matched.count))") {
                            showingMatched.toggle()
                        }
                        .accessibilityValue(showingMatched ? Text("Expanded") : Text("Collapsed"))
                        if showingMatched {
                            ForEach(matched, id: \.sourceRef) { row in
                                MatchedRow(row: row, model: model)
                            }
                        }
                    }
                }

                if !unmatched.isEmpty {
                    Section {
                        Button(showingUnmatched ? "Hide the list" : "Show the list") {
                            showingUnmatched.toggle()
                        }
                        .accessibilityValue(showingUnmatched ? Text("Expanded") : Text("Collapsed"))
                        if showingUnmatched {
                            ForEach(unmatched, id: \.sourceRef) { row in
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(Self.label(for: row))
                                    if let note = row.note {
                                        Text(note).font(.footnote)
                                    }
                                }
                                .foregroundStyle(Color.textSecondary)
                            }
                        }
                    } header: {
                        Text("Not found (\(unmatched.count))")
                    } footer: {
                        Text("These could not be matched to a title, so they cannot be imported. Nothing is lost — you can add them by hand later.")
                    }
                }

                if !preview.problems.isEmpty {
                    notes("Rows that could not be read", preview.problems)
                }
            }

            Divider()
            Button {
                Task { await model.commit() }
            } label: {
                Text(model.selectedCount == 0
                     ? "Nothing selected"
                     : "Import \(model.selectedCount)")
                    .frame(maxWidth: .infinity)
            }
            .prominentAction()
            .disabled(model.selectedCount == 0)
            .padding()
        }
    }


    private func notes(_ title: LocalizedStringKey, _ lines: [String]) -> some View {
        Section(title) {
            ForEach(lines, id: \.self) { line in
                Text(line)
                    .font(.footnote)
                    .foregroundStyle(Color.textSecondary)
            }
        }
    }

    /// The file's own words for a row, which is all an unmatched one has.
    static func label(for row: ImportRowResponse) -> String {
        guard let year = row.year else { return row.titleText }
        return "\(row.titleText) (\(year))"
    }

    /// One key per source rather than a name substituted into a sentence:
    /// "Read as %@" reads badly in a language that declines the noun, and
    /// there are only a handful of them.
    static func sourceDescription(_ source: ImportPreviewResponse.Source) -> LocalizedStringKey {
        switch source {
        case .watchGuru: return "Read as a Watch Guru export"
        case .imdb: return "Read as an IMDb export"
        case .letterboxd: return "Read as a Letterboxd export"
        case .netflix: return "Read as a Netflix export"
        case .tvTime: return "Read as a TV Time export"
        case .todoMovies: return "Read as a TodoMovies backup"
        case .unknown, .unknownDefaultOpenApi: return "Read as an unrecognised file"
        }
    }
}

/// A row that resolved cleanly, and can simply be switched off.
private struct MatchedRow: View {

    let row: ImportRowResponse
    let model: ImportModel

    var body: some View {
        Button {
            model.toggle(row)
        } label: {
            HStack {
                // The row is the control: the tick is what it looks like, not
                // a second smaller control saying the same thing.
                Image(systemName: model.isSelected(row) ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(model.isSelected(row) ? Color.accentColor : .textSecondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.titleName ?? row.titleText)
                    if let detail = Self.detail(for: row) {
                        Text(detail)
                            .font(.footnote)
                            .foregroundStyle(Color.textSecondary)
                    }
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(model.isSelected(row) ? .isSelected : [])
    }

    /// Episode, date, rating, and anything the matcher wants to say.
    static func detail(for row: ImportRowResponse) -> String? {
        var parts: [String] = []
        // The server marks a "want to watch" row by its reference; it is
        // added to the Watchlist and records no viewing.
        if row.sourceRef.hasPrefix("watchlist:") {
            parts.append(String(localized: "Goes to your Watchlist"))
        }
        // And a list entry by its list's name (#256): on that list, no viewing.
        if let list = ImportModel.listName(of: row.sourceRef) {
            parts.append(String(localized: "Goes to your list “\(list)”"))
        }
        if let code = row.episodeCode { parts.append(EpisodePlace.short(code)) }
        if let watchedAt = row.watchedAt {
            // A day here, not a moment: the file says no more.
            parts.append(Calendar.current.startOfDay(fromServer: watchedAt).formatted(date: .abbreviated, time: .omitted))
        }
        if let rating = row.rating {
            parts.append(rating.formatted(.number.precision(.fractionLength(0...1))))
        }
        if let note = row.note { parts.append(note) }
        return parts.isEmpty ? nil : parts.joined(separator: "  ·  ")
    }
}

/// A row the server could not settle, and the candidates it found.
///
/// Nothing is preselected. The app choosing here and the user not noticing is
/// precisely how a library ends up with the wrong *Fargo* in it.
private struct AmbiguousRow: View {

    let row: ImportRowResponse
    let model: ImportModel

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(PreviewList.label(for: row))
            ForEach(row.candidates, id: \.titleId) { candidate in
                Button {
                    model.choose(row, titleId: candidate.titleId)
                } label: {
                    HStack {
                        Image(systemName: model.chosenTitle(for: row) == candidate.titleId
                              ? "largecircle.fill.circle"
                              : "circle")
                            .foregroundStyle(model.chosenTitle(for: row) == candidate.titleId
                                             ? Color.accentColor
                                             : .textSecondary)
                        Text(Self.candidateLabel(candidate))
                            .font(.subheadline)
                    }
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.vertical, 4)
    }

    static func candidateLabel(_ candidate: ImportCandidateResponse) -> String {
        guard let year = candidate.year else { return candidate.titleName }
        return "\(candidate.titleName) (\(year))"
    }
}
