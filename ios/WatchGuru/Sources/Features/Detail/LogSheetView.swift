import SwiftUI
import WatchGuruAPI

/// The sheet after "Mark … watched": what was logged, the streak it kept
/// going, a rating, and the next episode one tap away.
///
/// The moment after finishing an episode is when people have an opinion and
/// the next one queued, so both are offered here instead of somewhere further
/// down the title screen. Nothing on it is required: Done, or a swipe down,
/// leaves the log exactly as the button made it.
///
/// The rating is the series' rating, the one the library entry keeps. Ratings
/// per episode would need the server to store them; until then the sheet says
/// what it rates, so nobody thinks they scored this one episode.
struct LogSheetView: View {
    let logged: TitleDetailModel.LoggedEpisode
    let titleName: String
    /// Nil when the title is not in the library, so there is nothing to rate.
    let entry: LibraryEntry?
    /// The episode after this one, if there is one to mark.
    let nextCode: String?
    let nextName: String?
    let isMarking: Bool
    let setRating: (Int64, Int?) -> Void
    let markNext: () -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                header
                if let streak = logged.streak, streak.current >= 2 {
                    StreakLine(streak: streak)
                }
                if let entry {
                    RatingBlock(entry: entry, isMarking: isMarking, setRating: setRating)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 20)
            .padding(.top, 28)
            .padding(.bottom, 12)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom) { actions }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 6) {
            Label {
                if let code = logged.code {
                    Text("Watched · \(code)")
                } else {
                    Text("Watched")
                }
            } icon: {
                Image(systemName: "checkmark.circle.fill")
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(Color.accentColor)

            if let name = logged.name {
                Text(name)
                    .font(.title2.bold())
                    .accessibilityAddTraits(.isHeader)
            }

            Text("\(titleName) · Today, \(logged.watchedAt.formatted(date: .omitted, time: .shortened))")
                .font(.subheadline)
                .foregroundStyle(.secondary)

            if logged.queued {
                Label("Saved on this phone. It's sent when you're back online.", systemImage: "icloud.slash")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .padding(.top, 4)
            }
        }
    }

    private var actions: some View {
        HStack(spacing: 10) {
            Button("Done") { dismiss() }
                .buttonStyle(.bordered)
                .controlSize(.large)
                .frame(maxWidth: nextCode == nil ? .infinity : nil)

            if let nextCode {
                Button(action: markNext) {
                    Group {
                        if let nextName {
                            Text("Next: \(nextCode) \(nextName)")
                        } else {
                            Text("Mark \(nextCode) watched")
                        }
                    }
                    .lineLimit(1)
                    .frame(maxWidth: .infinity)
                }
                .prominentAction()
                .controlSize(.large)
                .disabled(isMarking)
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(.bar)
    }
}

/// "6-day streak. Your best is 9." Only from two days: a one-day streak is
/// just today, and congratulating it would be noise.
private struct StreakLine: View {
    let streak: TitleDetailModel.LoggedEpisode.Streak

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "flame.fill")
                .font(.title3)
                .foregroundStyle(.orange)
                .frame(width: 40, height: 40)
                .background(Color.orange.opacity(0.16), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(streak.current)-day streak")
                    .font(.headline)
                Group {
                    if streak.current >= streak.longest {
                        Text("Your longest yet.")
                    } else {
                        Text("Your best is \(streak.longest) days.")
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// Five stars holding the ten-point scale: the left half of a star is the
/// odd number, the whole star the even one, as rating apps people already
/// know do it. Tapping the current value again takes the rating back.
private struct RatingBlock: View {
    let entry: LibraryEntry
    let isMarking: Bool
    let setRating: (Int64, Int?) -> Void

    private var current: Int? { entry.rating.map { Int($0.rounded()) } }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text("Rate the series")
                    .font(.headline)
                Spacer()
                Group {
                    if let current {
                        Text("\(current) / 10")
                    } else {
                        Text("Not rated")
                    }
                }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.secondary)
                .monospacedDigit()
            }

            HStack(spacing: 6) {
                ForEach(1...5, id: \.self) { star in
                    StarCell(fill: fill(of: star)) { half in
                        pick(star * 2 - (half ? 1 : 0))
                    }
                }
            }
            .disabled(isMarking)
            .accessibilityElement()
            .accessibilityLabel("Your rating out of ten")
            .accessibilityValue(current.map { Text("\($0) out of 10") } ?? Text("Not rated"))
            .accessibilityAdjustableAction { direction in
                switch direction {
                case .increment: pick(min(10, (current ?? 0) + 1), toggles: false)
                case .decrement:
                    let lower = (current ?? 0) - 1
                    pick(lower > 0 ? lower : nil, toggles: false)
                @unknown default: break
                }
            }

            Text("Tap the left half of a star for an odd number.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
    }

    /// 0 empty, 1 half, 2 full.
    private func fill(of star: Int) -> Int {
        max(0, min(2, (current ?? 0) - (star - 1) * 2))
    }

    private func pick(_ value: Int?, toggles: Bool = true) {
        let next = toggles && value == current ? nil : value
        guard next != current else { return }
        setRating(entry.itemId, next)
    }
}

private struct StarCell: View {
    /// 0 empty, 1 half, 2 full.
    let fill: Int
    let tapped: (_ leftHalf: Bool) -> Void

    var body: some View {
        Image(systemName: fill == 2 ? "star.fill" : fill == 1 ? "star.leadinghalf.filled" : "star")
            .font(.system(size: 34))
            .foregroundStyle(fill > 0 ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(.tertiary))
            .frame(width: 48, height: 48)
            .overlay {
                HStack(spacing: 0) {
                    Color.clear.contentShape(Rectangle()).onTapGesture { tapped(true) }
                    Color.clear.contentShape(Rectangle()).onTapGesture { tapped(false) }
                }
            }
    }
}
