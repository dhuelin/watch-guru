import SwiftUI
import WatchGuruAPI

/// One episode on its own: the still, when it aired, the plot, and the
/// watched control.
///
/// A sheet rather than a pushed screen: it is a look at one row of the list
/// behind it, and the list should still be there, scrolled where it was,
/// when it closes.
struct EpisodeDetailView: View {
    /// Read live from the season list, so a mark made here shows here.
    let episode: EpisodeResponse
    let seriesTitle: String
    /// Stands in for a missing still.
    let posterURL: URL?
    let isMarking: Bool
    let toggleWatched: () -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    StillView(
                        url: episode.stillUrl.flatMap(URL.init(string:)),
                        fallbackURL: posterURL,
                        title: seriesTitle
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))

                    VStack(alignment: .leading, spacing: 4) {
                        Text(episode.place.short)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .accessibilityLabel(episode.place.spoken)
                        if let name = episode.name {
                            Text(name)
                                .font(.title2.bold())
                                .accessibilityAddTraits(.isHeader)
                        }
                        if let facts {
                            Text(facts)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                    }

                    watchedButton

                    if episode.watched {
                        Text(episode.watchCount > 1
                             ? String(localized: "Watched \(episode.watchCount) times")
                             : String(localized: "Watched"))
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }

                    if let overview = episode.overview, !overview.isEmpty {
                        Text(overview)
                            .font(.body)
                            .fixedSize(horizontal: false, vertical: true)
                    } else {
                        Text("No description yet.")
                            .font(.body)
                            .foregroundStyle(.secondary)
                    }
                }
                .padding()
            }
            .navigationTitle(seriesTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    @ViewBuilder
    private var watchedButton: some View {
        if episode.aired {
            Button(action: toggleWatched) {
                Label(
                    episode.watched ? "Mark unwatched" : "Mark watched",
                    systemImage: episode.watched ? "checkmark.circle.fill" : "checkmark.circle"
                )
                .frame(maxWidth: .infinity)
            }
            .prominentAction()
            .tint(episode.watched ? .gray : .accentColor)
            .controlSize(.large)
            .disabled(isMarking)
        }
    }

    /// Air date and runtime on one line, whichever are known.
    private var facts: String? {
        var parts: [String] = []
        if let airDate = episode.airDate {
            // A calendar date sent as midnight UTC: formatted in UTC, or
            // anyone west of Greenwich sees the day before.
            var style = Date.FormatStyle.dateTime.day().month().year()
            style.timeZone = .gmt
            let day = airDate.formatted(style)
            parts.append(episode.aired ? day : String(localized: "Airs \(day)"))
        } else if !episode.aired {
            parts.append(String(localized: "Not yet aired"))
        }
        if let minutes = episode.runtimeMinutes, minutes > 0 {
            parts.append(String(localized: "\(minutes) min"))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}
