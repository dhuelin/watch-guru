import SwiftUI
import WatchGuruAPI

/// Coming up: new episodes of the series in the library, by the day they air.
///
/// Three ways to read the same list, picked from the toolbar and remembered
/// per device: a list of the days that have something on (the default), a
/// week strip, and a month grid. Days only: the catalogue knows the day an
/// episode airs and not the hour, so no time is ever shown.
struct ComingUpView<Header: View>: View {
    let model: ComingUpModel
    /// The Up Next / Coming Up switcher, scrolled with the days.
    let header: Header
    /// Opens a series: pushed on a phone, beside the list on an iPad.
    let open: (Int64) -> Void

    @AppStorage(ComingUpLayout.storageKey) private var layout = ComingUpLayout.list
    @Environment(Session.self) private var session

    /// Whether there is an episode to be notified about.
    private var hasUpcoming: Bool {
        model.state.value?.contains { $0.day >= model.today } ?? false
    }

    var body: some View {
        content
            .offersNotifications(when: hasUpcoming)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Picker("Show as", selection: $layout) {
                            ForEach(ComingUpLayout.allCases) { option in
                                Label {
                                    Text(option.title)
                                } icon: {
                                    Image(systemName: option.symbol)
                                }
                                .tag(option)
                            }
                        }
                    } label: {
                        Label("Show as", systemImage: layout.symbol)
                    }
                }
            }
    }

    @ViewBuilder
    private var content: some View {
        if let entries = model.state.value {
            ScrollView {
                // Lazy: Later can hold months of a daily show.
                LazyVStack(alignment: .leading, spacing: 16) {
                    header
                    if hasUpcoming, session.notifications.isOffered {
                        NotificationAskCard()
                    }
                    switch layout {
                    case .list:
                        ComingUpList(entries: entries, today: model.today, open: open)
                    case .week:
                        ComingUpWeek(model: model, open: open)
                    case .month:
                        ComingUpMonth(model: model, open: open)
                    }
                }
                .padding(.horizontal)
                .padding(.vertical, 8)
            }
            .background(Color.screenBackground)
            .pullToRefresh { await model.load() }
        } else {
            HomeStateScroll(header: header) {
                switch model.state {
                case .failed(let failure):
                    FailureView(failure: failure) { Task { await model.load() } }
                default:
                    SkeletonList()
                }
            }
            .pullToRefresh { await model.load() }
        }
    }
}

// MARK: - List

/// The days that have something on: one group a day for the coming week,
/// then everything after it under Later, each row carrying its own date.
private struct ComingUpList: View {
    let entries: [ComingUpEntry]
    let today: Date
    let open: (Int64) -> Void

    private var calendar: Calendar { .current }

    var body: some View {
        let upcoming = entries.filter { $0.day >= today }
        if upcoming.isEmpty {
            ContentUnavailableView {
                Label("Nothing coming up", systemImage: "calendar.badge.clock")
            } description: {
                Text("When new episodes of your series are announced, they show up here.")
            } actions: {
                FindSomethingButton()
            }
            .padding(.top, 40)
        } else {
            let weekEnd = calendar.date(byAdding: .day, value: 7, to: today) ?? today
            let soon = Dictionary(grouping: upcoming.filter { $0.day < weekEnd }, by: \.day)
            let later = upcoming.filter { $0.day >= weekEnd }

            ForEach(soon.keys.sorted(), id: \.self) { day in
                DayHeader(title: Self.dayTitle(day, today: today, calendar: calendar),
                          subtitle: day.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)))
                EpisodeCard(entries: soon[day] ?? [], showDate: false, open: open)
            }
            if !later.isEmpty {
                // Later by month, each month's rows one by one so a long
                // stretch of a daily show loads as it scrolls.
                let months = Dictionary(grouping: later) {
                    calendar.dateInterval(of: .month, for: $0.day)?.start ?? $0.day
                }
                DayHeader(title: String(localized: "Later"), subtitle: nil)
                ForEach(months.keys.sorted(), id: \.self) { month in
                    Text(month.formatted(.dateTime.month(.wide).year()))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Color.textSecondary)
                        .accessibilityAddTraits(.isHeader)
                    ForEach(months[month] ?? []) { entry in
                        ComingUpRow(entry: entry, showDate: true) { open(entry.response.titleId) }
                            .background(Color.cardBackground,
                                        in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    }
                }
            }
        }
    }

    static func dayTitle(_ day: Date, today: Date, calendar: Calendar) -> String {
        if calendar.isDate(day, inSameDayAs: today) {
            return String(localized: "Today")
        }
        if let tomorrow = calendar.date(byAdding: .day, value: 1, to: today),
           calendar.isDate(day, inSameDayAs: tomorrow) {
            return String(localized: "Tomorrow")
        }
        return day.formatted(.dateTime.weekday(.wide))
    }
}

private struct DayHeader: View {
    let title: String
    let subtitle: String?

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(title).font(.title3.bold())
            if let subtitle {
                Text(subtitle).font(.subheadline).foregroundStyle(Color.textSecondary)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.top, 8)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }
}

// MARK: - Week

/// A week strip with a dot under each day that has an episode, and the
/// chosen day's episodes under it. Pages a week at a time.
private struct ComingUpWeek: View {
    let model: ComingUpModel
    let open: (Int64) -> Void

    @State private var weekStart: Date?
    @State private var selected: Date?

    private var calendar: Calendar { .current }

    var body: some View {
        let today = model.today
        let start = weekStart ?? Self.startOfWeek(today, calendar: calendar)
        let chosen = selected ?? today
        let days = (0..<7).compactMap { calendar.date(byAdding: .day, value: $0, to: start) }
        let previous = calendar.date(byAdding: .day, value: -7, to: start) ?? start
        let next = calendar.date(byAdding: .day, value: 7, to: start) ?? start
        let canGoBack = previous >= model.window.lowerBound
        let canGoForward = (calendar.date(byAdding: .day, value: 6, to: next) ?? next) <= model.window.upperBound
        let holdsToday = days.contains { calendar.isDate($0, inSameDayAs: today) }

        PagingHeader(
            title: Self.rangeTitle(days, today: today, calendar: calendar),
            previousLabel: "Previous week",
            nextLabel: "Next week",
            canGoBack: canGoBack,
            canGoForward: canGoForward,
            back: { page(to: previous) },
            forward: { page(to: next) },
            today: holdsToday ? nil : { page(to: Self.startOfWeek(today, calendar: calendar)) }
        )

        HStack(spacing: 4) {
            ForEach(days, id: \.self) { day in
                DayCell(
                    day: day,
                    weekday: day.formatted(.dateTime.weekday(.abbreviated)),
                    hasEpisodes: !model.entries(on: day).isEmpty,
                    isSelected: calendar.isDate(day, inSameDayAs: chosen),
                    isToday: calendar.isDate(day, inSameDayAs: today),
                    isPast: day < today
                ) {
                    selected = day
                }
            }
        }
        // Seven cells must fit across: cap the type size rather than overflow.
        .dynamicTypeSize(...DynamicTypeSize.accessibility2)
        .pageSwipe(
            back: canGoBack ? { page(to: previous) } : nil,
            forward: canGoForward ? { page(to: next) } : nil
        )

        SelectedDay(day: chosen, entries: model.entries(on: chosen), today: today, open: open)
    }

    private func page(to start: Date) {
        weekStart = start
        // Today when the week holds it, otherwise the week's first day with
        // something on, otherwise its first day.
        let days = (0..<7).compactMap { calendar.date(byAdding: .day, value: $0, to: start) }
        selected = days.first { calendar.isDate($0, inSameDayAs: model.today) }
            ?? days.first { !model.entries(on: $0).isEmpty }
            ?? start
    }

    static func startOfWeek(_ day: Date, calendar: Calendar) -> Date {
        calendar.dateInterval(of: .weekOfYear, for: day)?.start ?? day
    }

    static func rangeTitle(_ days: [Date], today: Date, calendar: Calendar) -> String {
        if days.contains(where: { calendar.isDate($0, inSameDayAs: today) }) {
            return String(localized: "This week")
        }
        guard let first = days.first, let last = days.last else { return "" }
        return (first..<last).formatted(.interval.day().month(.abbreviated))
    }
}

// MARK: - Month

/// A month grid with dots, paged a month at a time; tapping a day shows its
/// episodes under the grid.
private struct ComingUpMonth: View {
    let model: ComingUpModel
    let open: (Int64) -> Void

    @State private var monthStart: Date?
    @State private var selected: Date?

    private var calendar: Calendar { .current }
    private let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: 7)

    var body: some View {
        let today = model.today
        let start = monthStart ?? (calendar.dateInterval(of: .month, for: today)?.start ?? today)
        let chosen = selected ?? today
        let previous = calendar.date(byAdding: .month, value: -1, to: start) ?? start
        let next = calendar.date(byAdding: .month, value: 1, to: start) ?? start

        // Only months wholly inside what was loaded: a month half outside
        // it would show days as empty that were never asked for.
        let canGoBack = previous >= model.window.lowerBound
        let canGoForward = (calendar.dateInterval(of: .month, for: next)
            .flatMap { calendar.date(byAdding: .day, value: -1, to: $0.end) } ?? next) <= model.window.upperBound
        let holdsToday = calendar.isDate(today, equalTo: start, toGranularity: .month)

        PagingHeader(
            title: start.formatted(.dateTime.month(.wide).year()),
            previousLabel: "Previous month",
            nextLabel: "Next month",
            canGoBack: canGoBack,
            canGoForward: canGoForward,
            back: { page(to: previous) },
            forward: { page(to: next) },
            today: holdsToday ? nil : { page(to: calendar.dateInterval(of: .month, for: today)?.start ?? today) }
        )

        LazyVGrid(columns: columns, spacing: 4) {
            let symbols = Self.weekdaySymbols(calendar: calendar)
            ForEach(symbols.indices, id: \.self) { index in
                Text(symbols[index])
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Color.textSecondary)
                    .frame(maxWidth: .infinity)
                    .accessibilityHidden(true)
            }
            ForEach(Self.gridDays(for: start, calendar: calendar), id: \.self) { slot in
                if let day = slot.day {
                    DayCell(
                        day: day,
                        weekday: nil,
                        hasEpisodes: !model.entries(on: day).isEmpty,
                        isSelected: calendar.isDate(day, inSameDayAs: chosen),
                        isToday: calendar.isDate(day, inSameDayAs: today),
                        isPast: day < today
                    ) {
                        selected = day
                    }
                } else {
                    Color.clear.frame(height: 44).accessibilityHidden(true)
                }
            }
        }
        // Seven cells must fit across: cap the type size rather than overflow.
        .dynamicTypeSize(...DynamicTypeSize.accessibility2)
        .pageSwipe(
            back: canGoBack ? { page(to: previous) } : nil,
            forward: canGoForward ? { page(to: next) } : nil
        )

        SelectedDay(day: chosen, entries: model.entries(on: chosen), today: today, open: open)
    }

    private func page(to start: Date) {
        monthStart = start
        let inMonth = calendar.isDate(model.today, equalTo: start, toGranularity: .month)
        selected = inMonth ? model.today : start
    }

    /// A slot of the grid: a day, or a blank before the first.
    struct Slot: Hashable {
        let index: Int
        let day: Date?
    }

    static func gridDays(for monthStart: Date, calendar: Calendar) -> [Slot] {
        guard let range = calendar.range(of: .day, in: .month, for: monthStart) else { return [] }
        let weekday = calendar.component(.weekday, from: monthStart)
        let leading = (weekday - calendar.firstWeekday + 7) % 7
        var slots = (0..<leading).map { Slot(index: $0, day: nil) }
        for offset in 0..<range.count {
            slots.append(Slot(index: leading + offset,
                              day: calendar.date(byAdding: .day, value: offset, to: monthStart)))
        }
        return slots
    }

    /// The very short weekday symbols, starting on the locale's first day.
    static func weekdaySymbols(calendar: Calendar) -> [String] {
        let symbols = calendar.veryShortStandaloneWeekdaySymbols
        let first = calendar.firstWeekday - 1
        return (0..<7).map { symbols[(first + $0) % 7] }
    }
}

// MARK: - Shared pieces

private struct PagingHeader: View {
    let title: String
    let previousLabel: LocalizedStringKey
    let nextLabel: LocalizedStringKey
    let canGoBack: Bool
    let canGoForward: Bool
    let back: () -> Void
    let forward: () -> Void
    /// Back to the page with today; nil while that page is on screen.
    var today: (() -> Void)?

    var body: some View {
        HStack {
            Button(action: back) {
                Image(systemName: "chevron.backward").frame(width: 44, height: 44)
            }
            .disabled(!canGoBack)
            .accessibilityLabel(previousLabel)

            HStack(spacing: 8) {
                Text(title)
                    .font(.headline)
                    .accessibilityAddTraits(.isHeader)
                if let today {
                    Button("Today", action: today)
                        .buttonStyle(.bordered)
                }
            }
            .frame(maxWidth: .infinity)

            Button(action: forward) {
                Image(systemName: "chevron.forward").frame(width: 44, height: 44)
            }
            .disabled(!canGoForward)
            .accessibilityLabel(nextLabel)
        }
    }
}

private extension View {
    /// A sideways swipe pages like the arrows: towards the trailing edge is
    /// back, towards the leading edge is forward, so right-to-left languages
    /// swipe the other way. Nil stops at the edge of what was loaded. The
    /// arrows stay for VoiceOver and Switch Control.
    func pageSwipe(back: (() -> Void)?, forward: (() -> Void)?) -> some View {
        modifier(PageSwipe(back: back, forward: forward))
    }
}

private struct PageSwipe: ViewModifier {
    let back: (() -> Void)?
    let forward: (() -> Void)?

    @Environment(\.layoutDirection) private var direction
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            .contentShape(Rectangle())
            .simultaneousGesture(
                DragGesture(minimumDistance: 24)
                    .onEnded { drag in
                        let dx = drag.translation.width
                        // Mostly sideways and far enough: a vertical scroll that drifts is not a page turn.
                        guard abs(dx) > 60, abs(dx) > abs(drag.translation.height) * 1.5 else { return }
                        let towardsLeading = direction == .leftToRight ? dx < 0 : dx > 0
                        let action = towardsLeading ? forward : back
                        withAnimation(reduceMotion ? nil : .snappy) { action?() }
                    }
            )
    }
}

/// One day of the week strip or month grid: its number, a dot when
/// something airs, filled with the accent when chosen.
private struct DayCell: View {
    let day: Date
    let weekday: String?
    let hasEpisodes: Bool
    let isSelected: Bool
    let isToday: Bool
    let isPast: Bool
    let select: () -> Void

    var body: some View {
        Button(action: select) {
            VStack(spacing: 3) {
                if let weekday {
                    Text(weekday).font(.caption2.weight(.semibold)).opacity(0.8)
                }
                Text(day.formatted(.dateTime.day()))
                    .font(weekday == nil ? .body.weight(.semibold) : .title3.weight(.bold))
                Circle()
                    .fill(hasEpisodes ? (isSelected ? Color.onAccent : Color.accentColor) : Color.clear)
                    .frame(width: 5, height: 5)
            }
            .frame(maxWidth: .infinity, minHeight: weekday == nil ? 44 : 64)
            .foregroundStyle(isSelected ? Color.onAccent : (isPast ? Color.textSecondary : Color.primary))
            .background {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(isSelected ? Color.accentColor : Color.clear)
            }
            .overlay {
                if isToday && !isSelected {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(Color.accentColor, lineWidth: 1.5)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(day.formatted(.dateTime.weekday(.wide).day().month(.wide))))
        .accessibilityValue(hasEpisodes ? Text("New episodes") : Text(verbatim: ""))
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

/// The chosen day's episodes, under the week strip or month grid.
private struct SelectedDay: View {
    let day: Date
    let entries: [ComingUpEntry]
    let today: Date
    let open: (Int64) -> Void

    var body: some View {
        DayHeader(title: ComingUpList.dayTitle(day, today: today, calendar: .current),
                  subtitle: day.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)))
        if entries.isEmpty {
            Text("Nothing airs this day.")
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            EpisodeCard(entries: entries, showDate: false, open: open)
        }
    }
}

/// A day's episodes on one card, a divider between rows.
private struct EpisodeCard: View {
    let entries: [ComingUpEntry]
    let showDate: Bool
    let open: (Int64) -> Void

    var body: some View {
        VStack(spacing: 0) {
            ForEach(entries) { entry in
                ComingUpRow(entry: entry, showDate: showDate) { open(entry.response.titleId) }
                if entry.id != entries.last?.id {
                    Divider().padding(.leading, 66)
                }
            }
        }
        .background(Color.cardBackground, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }
}

/// Poster, series, episode and badge; on the right where it streams, or in
/// Later the date.
private struct ComingUpRow: View {
    let entry: ComingUpEntry
    let showDate: Bool
    let open: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let response = entry.response
        let large = typeSize.isAccessibilitySize

        Button(action: open) {
            HStack(spacing: 12) {
                PosterView(url: response.posterUrl.flatMap(URL.init(string:)), title: response.primaryTitle)
                    .frame(width: large ? 64 : 42)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .accessibilityHidden(true)

                VStack(alignment: .leading, spacing: 3) {
                    Text(response.primaryTitle)
                        .font(.headline)
                        .lineLimit(large ? 3 : 1)
                    Text(entry.episodeLine)
                        .font(.subheadline)
                        .foregroundStyle(Color.textSecondary)
                        .lineLimit(large ? 3 : 1)
                    if let badge = KindBadge.text(for: entry.kind) {
                        Text(badge)
                            .font(.caption2.weight(.heavy))
                            .textCase(.uppercase)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .foregroundStyle(Color.accentColor)
                            .background(Color.accentColor.opacity(0.14), in: RoundedRectangle(cornerRadius: 6))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                VStack(alignment: .trailing, spacing: 2) {
                    if entry.watched {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(Color.positive)
                            .accessibilityLabel(Text("Watched"))
                    }
                    if showDate {
                        Text(entry.day.formatted(.dateTime.day().month(.abbreviated)))
                            .font(.subheadline.weight(.semibold))
                    }
                    if let service = response.serviceName {
                        Text(service)
                            .font(.caption)
                            .foregroundStyle(Color.textSecondary)
                            .lineLimit(1)
                    }
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}

enum KindBadge {
    static func text(for kind: ComingUpResponse.Kind) -> String? {
        switch kind {
        case .episode, .unknownDefaultOpenApi: nil
        case .seriesPremiere: String(localized: "Series premiere")
        case .seasonPremiere: String(localized: "New season")
        case .midSeasonFinale: String(localized: "Mid-season finale")
        case .seasonFinale: String(localized: "Season finale")
        }
    }
}
