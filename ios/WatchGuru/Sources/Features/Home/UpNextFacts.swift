import Foundation
import WatchGuruAPI

extension UpNextResponse {

    /// How many episodes are watched, counting the one just marked.
    func watched(with done: Bool) -> Int {
        done ? min(watchedEpisodes + 1, max(airedEpisodes, watchedEpisodes)) : watchedEpisodes
    }

    /// How many aired episodes are left to watch, the next one included.
    func left(with done: Bool) -> Int {
        max(airedEpisodes - watched(with: done), 0)
    }

    /// Whether the next episode came out within the last week (#482): a series
    /// watched week by week sits wherever its last viewing puts it, and this
    /// is what makes its new episode stand out there.
    func isNew(now: Date = .now, calendar: Calendar = .current) -> Bool {
        guard let nextEpisodeAirDate,
              let weekAgo = calendar.date(byAdding: .day, value: -7, to: calendar.startOfDay(for: now))
        else { return false }
        return ComingUpEntry.localDay(fromUTCMidnight: nextEpisodeAirDate, calendar: calendar) > weekAgo
    }
}
