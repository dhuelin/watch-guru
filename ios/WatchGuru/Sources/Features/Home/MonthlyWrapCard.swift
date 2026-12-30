import SwiftUI
import WatchGuruAPI

/// Last month in one card on Up Next (#257): in the first week of a month,
/// how much was watched and the three titles it went to, to share as a
/// story. Dismissed per month.
struct MonthlyWrapCard: View {
    let wrap: MonthlyWrapResponse
    let dismiss: () -> Void

    /// The days of a month the card shows on: long enough to be seen by
    /// somebody who opens the app weekly, short enough to stay about "last
    /// month".
    nonisolated static let shownDays = 1...7

    nonisolated static func isShown(on date: Date, calendar: Calendar = .current) -> Bool {
        shownDays.contains(calendar.gregorian.component(.day, from: date))
    }

    /// What a dismissal is remembered under: one month's card, not all.
    nonisolated static func key(_ wrap: MonthlyWrapResponse) -> String {
        key(year: wrap.year, month: wrap.month)
    }

    /// The month before `date` where this phone is, as `key` writes it: the
    /// server's months are Gregorian.
    nonisolated static func previousMonthKey(_ date: Date, calendar: Calendar = .current) -> String {
        let calendar = calendar.gregorian
        let previous = calendar.date(byAdding: .month, value: -1, to: date) ?? date
        let parts = calendar.dateComponents([.year, .month], from: previous)
        return key(year: parts.year ?? 0, month: parts.month ?? 0)
    }

    private nonisolated static func key(year: Int, month: Int) -> String {
        String(format: "%04ld-%02ld", locale: Locale(identifier: "en_US_POSIX"), year, month)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text("Your \(MonthlyWrapCard.monthName(wrap))")
                    .font(.headline)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button(action: dismiss) {
                    Image(systemName: "xmark")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Color.textSecondary)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(Text("Hide"))
            }
            .padding(.bottom, -12)

            MonthlyWrapCard.figure(wrap.minutes)
                .font(.system(size: 40, weight: .heavy))
            Text("\(wrap.titles) titles · \(wrap.films) films · \(wrap.episodes) episodes")
                .font(.subheadline)
                .foregroundStyle(Color.textSecondary)

            if !wrap.topTitles.isEmpty {
                HStack(spacing: 10) {
                    ForEach(wrap.topTitles, id: \.titleId) { title in
                        PosterView(url: title.posterUrl.flatMap(URL.init(string:)), title: title.title)
                            .frame(width: 64)
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(wrap.topTitles.map(\.title).joined(separator: ", ")))
            }

            ShareCardLink(kind: .monthlyWrap, message: shareMessage, make: { [wrap] in
                await MonthlyWrapShareCard.png(wrap: wrap)
            }) {
                Label("Share", systemImage: "square.and.arrow.up")
                    .font(.subheadline.weight(.semibold))
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(.background, in: Capsule())
            }
            .padding(.top, 4)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .background(Color.accentColor.opacity(0.16), in: RoundedRectangle(cornerRadius: 22, style: .continuous))
    }

    private var shareMessage: String {
        String(localized: "My \(MonthlyWrapCard.monthName(wrap)) on Watch Guru.")
    }

    /// "November", in the app's language; standalone, as a heading.
    static func monthName(_ wrap: MonthlyWrapResponse) -> String {
        var components = DateComponents()
        components.year = wrap.year
        components.month = wrap.month
        components.day = 1
        let gregorian = Calendar.current.gregorian
        guard let date = gregorian.date(from: components) else { return "" }
        var month = Date.FormatStyle.dateTime.month(.wide)
        month.calendar = gregorian
        return date.formatted(month)
    }

    /// "12 h", or minutes under an hour.
    static func figure(_ minutes: Int64) -> Text {
        minutes >= 60 ? Text("\(minutes / 60) h") : Text("\(minutes) min")
    }
}

/// The wrap as a story-sized card (#257).
private struct MonthlyWrapShareCard: View {
    let wrap: MonthlyWrapResponse
    let posters: [Int64: UIImage]

    static func png(wrap: MonthlyWrapResponse) async -> Data? {
        var posters: [Int64: UIImage] = [:]
        await withTaskGroup(of: (Int64, UIImage?).self) { group in
            for title in wrap.topTitles {
                let id = title.titleId
                let url = title.posterUrl
                group.addTask { (id, await ShareCardRenderer.poster(url)) }
            }
            for await (id, poster) in group {
                posters[id] = poster
            }
        }
        return render(wrap: wrap, posters: posters)
    }

    @MainActor
    private static func render(wrap: MonthlyWrapResponse, posters: [Int64: UIImage]) -> Data? {
        ShareCardRenderer.png(of: MonthlyWrapShareCard(wrap: wrap, posters: posters))
    }

    var body: some View {
        ShareCardCanvas {
            VStack(alignment: .leading, spacing: 14) {
                // "My", not the app's "Your": the sharer is speaking.
                Text("My \(MonthlyWrapCard.monthName(wrap))")
                    .font(.system(size: 30, weight: .heavy))
                MonthlyWrapCard.figure(wrap.minutes)
                    .font(.system(size: 92, weight: .heavy))
                    .minimumScaleFactor(0.5)
                    .lineLimit(1)
                Text("\(wrap.titles) titles · \(wrap.films) films · \(wrap.episodes) episodes")
                    .font(.system(size: 16))
                    .foregroundStyle(Color.textSecondary)
                if !wrap.topTitles.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Most watched")
                            .font(.system(size: 14, weight: .semibold))
                            .textCase(.uppercase)
                            .foregroundStyle(Color.textSecondary)
                        // HStack, not a lazy container: ImageRenderer draws
                        // in one pass.
                        HStack(alignment: .top, spacing: 12) {
                            ForEach(wrap.topTitles, id: \.titleId) { title in
                                VStack(alignment: .leading, spacing: 6) {
                                    ShareCardPoster(image: posters[title.titleId], title: title.title)
                                    Text(verbatim: title.title)
                                        .font(.system(size: 13, weight: .semibold))
                                        .lineLimit(2)
                                }
                                .frame(width: 92)
                            }
                        }
                    }
                    .padding(.top, 18)
                }
            }
        }
    }
}
