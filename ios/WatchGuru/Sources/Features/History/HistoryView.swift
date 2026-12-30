import SwiftUI
import WatchGuruAPI

/// The viewing history: a timeline by day, and the place mistakes get
/// corrected.
struct HistoryView: View {

    @Environment(Session.self) private var session
    @Environment(\.scenePhase) private var scenePhase
    @State private var model: HistoryModel?
    @State private var editing: WatchEventResponse?
    @State private var bringingHistory = false
    @State private var pickingRange = false
    @State private var pickingService = false

    var body: some View {
        // Not a Group: that hands its modifiers to whatever it holds, and the
        // list going away with its last row would count as leaving History.
        ZStack {
            if let model {
                content(model)
            } else {
                ProgressView()
            }
        }
        .navigationTitle("History")
        .task {
            if model == nil {
                let created = HistoryModel(client: session.client)
                created.undo = session.undo
                created.onDeleted = { [session] in session.watchRevision += 1 }
                model = created
                await created.load()
                await created.loadServices()
            }
        }
        .sheet(item: $editing) { event in
            if let model {
                NavigationStack {
                    EditEventView(event: event, services: model.services) { watchedAt, serviceId, review in
                        Task { await model.edit(event, watchedAt: watchedAt, serviceId: serviceId, review: review) }
                        editing = nil
                    }
                }
                // The sheet covers the tab's banner, so it carries its own:
                // an earlier correction may be refused while it is open.
                .undoBanner()
            }
        }
        .sheet(isPresented: $bringingHistory) { BringHistoryView() }
        // An import or a sync has ended, maybe after its sheet was closed:
        // the screen may no longer be empty, and may hold other services.
        .onChange(of: session.watchRevision) {
            guard let model, case .empty = model.state else { return }
            Task {
                await model.load()
                await model.loadServices()
            }
        }
        // Leaving ends the chance to undo, as it does on Android.
        .onDisappear { session.undo.settle() }
        .onChange(of: scenePhase) { if scenePhase == .background { session.undo.settle() } }
        .screenView(.history)
    }

    @ViewBuilder
    private func content(_ model: HistoryModel) -> some View {
        @Bindable var model = model

        // One container for every state, so the search box and what was typed
        // into it stay while the list under them changes.
        ZStack { list(model) }
            .searchable(
                text: $model.query,
                // Always there: on a long history a box that scrolls away is
                // a scroll back to the top.
                placement: .navigationBarDrawer(displayMode: .always),
                prompt: "Search your history")
            // Names of series and films are not words to correct.
            .autocorrectionDisabled()
            .scrollDismissesKeyboard(.immediately)
            .onSubmit(of: .search) { Task { await model.search() } }
            // A moment after the last letter: each search is a request. The
            // request is in a task of its own, for the next letter ends this
            // one and must not make a failure of it.
            .task(id: model.query) {
                try? await Task.sleep(for: .milliseconds(300))
                guard !Task.isCancelled else { return }
                Task { await model.search() }
            }
            .sensoryFeedback(.selection, trigger: model.type)
            .navigationDestination(isPresented: $pickingService) {
                // A pushed list with search rather than a menu (#537): a
                // country's services do not fit a menu anybody can scan.
                ServicePicker(
                    title: "Service", noneLabel: "Any service",
                    services: model.services, selection: $model.serviceId)
            }
            .onChange(of: model.serviceId) { Task { await model.load() } }
            .sheet(isPresented: $pickingRange) {
                DateRangeSheet(range: model.range) { picked in
                    pickingRange = false
                    guard picked != model.range else { return }
                    model.range = picked
                    Task { await model.load() }
                } cancel: {
                    pickingRange = false
                }
            }
    }

    @ViewBuilder
    private func list(_ model: HistoryModel) -> some View {
        if showsList(model) {
            List {
                filterChips(model)

                if model.state.value == nil {
                    Section {
                        if case .empty = model.state {
                            nothing(model)
                        } else {
                            ProgressView().frame(maxWidth: .infinity).padding()
                        }
                    }
                    .listRowBackground(Color.clear)
                }

                ForEach(model.state.value == nil ? [] : model.days) { day in
                    Section {
                        ForEach(day.events, id: \.id) { event in
                            Button {
                                editing = event
                            } label: {
                                HistoryRow(event: event)
                            }
                            .buttonStyle(.plain)
                            .swipeActions(edge: .trailing) {
                                Button(role: .destructive) {
                                    model.delete(event)
                                } label: {
                                    Label("Delete", systemImage: "trash")
                                }
                                .tint(Color.negativeFill)
                            }
                            // Edit and delete in a long-press menu too (#229).
                            .contextMenu {
                                Button {
                                    editing = event
                                } label: {
                                    Label("Edit", systemImage: "pencil")
                                }
                                Divider()
                                Button(role: .destructive) {
                                    model.delete(event)
                                } label: {
                                    Label("Delete", systemImage: "trash")
                                }
                            }
                            // The next page is asked for a little before the
                            // end is reached (#408), and again when the rows
                            // change under a row that stays on screen. In a
                            // task of its own: this one ends when the row
                            // scrolls away, and would take the request with it.
                            .task(id: model.settled) {
                                if model.nearsTheEnd(event) { Task { await model.loadMore() } }
                            }
                        }
                    } header: {
                        // The header says how much the day holds, so a screen
                        // reader hears "13 September, 3 viewings" rather than a
                        // date and then a silence to count through.
                        Text(day.date.formatted(.dateTime.day().month(.wide).year()))
                            .accessibilityLabel(
                                "\(day.date.formatted(.dateTime.day().month(.wide).year())), "
                                    + HistoryDays.spokenSummary(day))
                    }
                }

                switch model.end {
                case .loading:
                    // A new identity each time a page is asked for: a
                    // spinner that a list puts back in the same place shows
                    // without its spokes.
                    Section { ProgressView().id(model.asks).frame(maxWidth: .infinity) }
                        .listRowBackground(Color.clear)
                case .failed:
                    // Scrolling no longer asks again once a page has failed,
                    // so the way on is a button.
                    Section {
                        Button("Couldn't load more. Try again") {
                            Task { await model.loadMore(retry: true) }
                        }
                        .frame(maxWidth: .infinity)
                    }
                case .more, .complete:
                    EmptyView()
                }
            }
            .listStyle(.insetGrouped)
            .pullToRefresh { await model.load() }
        } else {
            switch model.state {
            case .loading:
                SkeletonList(posterWidth: 40, style: .insetGrouped)
            case .failed(let failure):
                FailureView(failure: failure) { Task { await model.load() } }
            default:
                nothing(model)
            }
        }
    }

    /// With rows, and once a filter was used without them too: a filter that
    /// leaves nothing must not take itself away (#416).
    private func showsList(_ model: HistoryModel) -> Bool {
        if case .failed = model.state { return false }
        return model.state.value != nil || model.hasBeenNarrowed
    }

    /// One row of chips above everything it scopes, as in the Library: what
    /// kind of thing, then when, then where.
    ///
    /// "What did I watch last October" is the question, so the span of days is
    /// a filter like any other rather than something buried in a menu.
    private func filterChips(_ model: HistoryModel) -> some View {
        Section {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(HistoryType.allCases) { type in
                        FilterChip(title: Text(type.label), isSelected: model.type == type) {
                            guard model.type != type else { return }
                            model.type = type
                            Task { await model.load() }
                        }
                    }
                    FilterChip(
                        title: Text(model.range.label), isSelected: !model.range.isAnyTime, systemImage: "calendar"
                    ) { pickingRange = true }
                    // What the chip is for, before what it says.
                    .accessibilityLabel("Dates")
                    .accessibilityValue(model.range.label)
                    // Voice Control hears what the chip shows as well.
                    .accessibilityInputLabels([Text(model.range.label), Text("Dates")])
                    if !model.services.isEmpty {
                        FilterChip(
                            title: serviceLabel(model), isSelected: model.serviceId != nil,
                            systemImage: "play.rectangle"
                        ) { pickingService = true }
                        .accessibilityLabel("Service")
                        .accessibilityValue(serviceLabel(model))
                        .accessibilityInputLabels([serviceLabel(model), Text("Service")])
                    }
                }
                // 4 more for each chip's tap area, as in the Library.
                .padding(.vertical, 4)
            }
            .listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
        }
    }

    /// A service's name is shown as it is; only "Any service" is copy.
    private func serviceLabel(_ model: HistoryModel) -> Text {
        model.services.first { $0.id == model.serviceId }.map { Text(verbatim: $0.name) } ?? Text("Any service")
    }

    private func nothing(_ model: HistoryModel) -> some View {
        ContentUnavailableView {
            Label("Nothing here", systemImage: "clock.arrow.circlepath")
        } description: {
            model.isNarrowed
                ? Text("No viewing matches that search.")
                : Text("Marking an episode will show it here.")
        } actions: {
            if model.isNarrowed {
                Button("Show all") { Task { await model.showAll() } }
                    .buttonStyle(.bordered)
            } else {
                FindSomethingButton()
                BringHistoryButton { bringingHistory = true }
            }
        }
    }
}

/// Picking the span of days, both bounds inclusive.
///
/// Two date pickers with switches rather than a range control, because SwiftUI
/// has no range picker and because either bound alone is a real question:
/// "since March" and "up to March" are both things people ask of a history.
/// The switches are what make "no bound that way" expressible at all — a bare
/// DatePicker always holds a date.
private struct DateRangeSheet: View {

    let apply: (DateRange) -> Void
    let cancel: () -> Void
    /// Whether the list is scoped to some days already.
    private let isNarrowed: Bool

    @State private var hasFrom: Bool
    @State private var hasTo: Bool
    @State private var from: Date
    @State private var to: Date

    init(range: DateRange, apply: @escaping (DateRange) -> Void, cancel: @escaping () -> Void) {
        self.apply = apply
        self.cancel = cancel
        isNarrowed = !range.isAnyTime
        _hasFrom = State(initialValue: range.from != nil)
        _hasTo = State(initialValue: range.to != nil)
        _from = State(initialValue: range.from ?? Date.now)
        _to = State(initialValue: range.to ?? Date.now)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle("From a date", isOn: $hasFrom)
                    if hasFrom {
                        DatePicker("From", selection: $from, displayedComponents: .date)
                    }
                }
                Section {
                    Toggle("Up to a date", isOn: $hasTo)
                    if hasTo {
                        // Never before the start: a range that ends before it
                        // begins renders as an empty history, which reads as
                        // "you watched nothing" rather than as a bad filter.
                        DatePicker(
                            "Up to",
                            selection: $to,
                            in: (hasFrom ? from : Date.distantPast)...,
                            displayedComponents: .date)
                    }
                }
                if isNarrowed {
                    Section { Button("Clear dates") { apply(.anyTime) } }
                }
            }
            .navigationTitle("Dates")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", action: cancel)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        apply(DateRange(from: hasFrom ? from : nil, to: hasTo ? to : nil))
                    }
                }
            }
        }
        .presentationDetents([.medium])
    }
}

/// Correcting one entry: when it was watched, where, and what was said of it.
///
/// A date rather than a date and a time. Nobody remembers that they started a
/// film at 20:47, and asking for a precision the user does not have invites a
/// wrong answer; the time of day is kept from the original event so a
/// correction to the date changes only the date.
private struct EditEventView: View {

    let event: WatchEventResponse
    let services: [StreamingServiceResponse]
    let onSave: (Date?, Int64?, ReviewWatch?) -> Void

    @Environment(\.dismiss) private var dismiss
    @FocusState private var noteFocused: Bool
    @State private var review: TitleDetailModel.LoggedEpisode.Review
    @State private var date: Date
    @State private var serviceId: Int64?

    init(
        event: WatchEventResponse,
        services: [StreamingServiceResponse],
        onSave: @escaping (Date?, Int64?, ReviewWatch?) -> Void
    ) {
        self.event = event
        self.services = services
        self.onSave = onSave
        _date = State(initialValue: event.watchedAt)
        _serviceId = State(initialValue: event.streamingServiceId)
        _review = State(initialValue: event.review)
    }

    var body: some View {
        Form {
            Section {
                Text(event.primaryTitle).font(.headline)
                if let subtitle = episodeLine(), let heard = episodeLine(EpisodePlace.spoken) {
                    Text(subtitle).font(.subheadline).foregroundStyle(Color.textSecondary)
                        .accessibilityLabel(heard)
                }
            }

            Section {
                // Not past today (#611), or past the day it already has.
                DatePicker(
                    "Watched on", selection: $date, in: ...max(event.watchedAt, .now), displayedComponents: .date
                )
            }

            if !choices.isEmpty {
                Section {
                    ServicePickerLink(
                        title: "Watched where", noneLabel: "Not recorded",
                        services: choices, offersNone: false, selection: $serviceId)
                }
            }

            // As on the sheet after "Mark watched" (#456).
            Section {
                RatingBlock(title: "Your rating", rating: review.rating, isBusy: false) { review.rating = $0 }
                MoodChips(mood: review.mood) { review.mood = $0 }
                VStack(alignment: .leading, spacing: 8) {
                    Text("Note").font(.headline)
                    TextField("What stayed with you? Only you see this.", text: $review.note, axis: .vertical)
                        .lineLimit(3...6)
                        .focused($noteFocused)
                        .onChange(of: review.note) { _, note in
                            let capped = TitleDetailModel.LoggedEpisode.Review.capped(note)
                            if capped != note { review.note = capped }
                        }
                }
            }
        }
        .scrollDismissesKeyboard(.interactively)
        // A swipe down must not take a note that was typed.
        .interactiveDismissDisabled(reviewChanged)
        .navigationTitle("Correct this entry")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            // Return makes a new line in a field that grows.
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("Done") { noteFocused = false }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") {
                    // Only what changed is sent: nil leaves a field alone
                    // server-side, so an untouched service is not resent and
                    // cannot be got wrong on the way.
                    // Today at a time still to come is the future too.
                    onSave(
                        movedDate.map { min($0, .now) },
                        serviceId == event.streamingServiceId ? nil : serviceId,
                        reviewChanged ? review.asSent : nil)
                }
                .disabled(movedDate == nil && serviceId == event.streamingServiceId && !reviewChanged)
            }
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
        }
    }

    private var reviewChanged: Bool { !review.hasSameContent(as: event.review) }

    /// The services to choose from, with the one already on the entry even
    /// when this country's list leaves it out (#537): a viewing synced from
    /// abroad, or recorded before the list was trimmed, must still show where
    /// it was, and choosing it again must be possible.
    private var choices: [StreamingServiceResponse] {
        guard let id = event.streamingServiceId,
              !services.contains(where: { $0.id == id }),
              let name = event.streamingServiceName
        else { return services }
        return [StreamingServiceResponse(id: id, name: name, slug: "", supportsSync: false)] + services
    }

    /// The new instant, keeping the original time of day, or nil if the day did
    /// not change.
    private var movedDate: Date? {
        let calendar = Calendar.current
        guard !calendar.isDate(date, inSameDayAs: event.watchedAt) else { return nil }

        let time = calendar.dateComponents([.hour, .minute, .second], from: event.watchedAt)
        return calendar.date(
            bySettingHour: time.hour ?? 12,
            minute: time.minute ?? 0,
            second: time.second ?? 0,
            of: date)
    }

    /// The episode's place, read short or heard in full (#381), and its name.
    private func episodeLine(_ place: (String) -> String = EpisodePlace.short) -> String? {
        let parts = [event.episodeCode.map(place), event.episodeName].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

private struct HistoryRow: View {
    let event: WatchEventResponse

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            // Its name stands beside it.
            PosterView(url: event.posterUrl.flatMap(URL.init(string:)), title: event.primaryTitle)
                .frame(width: 40)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(event.primaryTitle).font(.body).roomyLineLimit()
                if !subtitle().isEmpty {
                    Text(subtitle())
                        .font(.caption)
                        .foregroundStyle(Color.textSecondary)
                        .roomyLineLimit()
                        .accessibilityLabel(subtitle(EpisodePlace.spoken))
                }
                ViewingReview(event: event)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// The episode's place, read short or heard in full (#381), and the rest.
    private func subtitle(_ place: (String) -> String = EpisodePlace.short) -> String {
        var parts: [String] = []
        if let code = event.episodeCode { parts.append(place(code)) }
        if let name = event.episodeName { parts.append(name) }
        // A rewatch is marked as such: this is a record of viewings, not of
        // first viewings. Looked up, because a literal joined into this
        // String stayed English in every language.
        if event.rewatch { parts.append(String(localized: "Rewatch")) }
        if let service = event.streamingServiceName { parts.append(service) }
        return parts.joined(separator: " · ")
    }
}
