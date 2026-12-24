import Foundation

/// Where an episode sits in its series, the same on every screen and widget
/// (#347, docs/DESIGN.md "Copy"): "S2 E5" to read, localised (S2 F5, T2 E5,
/// S2 É5), and "season 2, episode 5" to hear.
///
/// Most answers carry only the server's code ("S02E05"), so a place is read
/// from that as well as made from numbers. A code in any other shape is
/// shown as it came.
struct EpisodePlace: Hashable, Sendable {
    let season: Int
    let episode: Int

    init(season: Int, episode: Int) {
        self.season = season
        self.episode = episode
    }

    /// The place in the server's code: "S" season "E" episode, digits only.
    init?(code: String) {
        let parts = code.uppercased().split(separator: "E", maxSplits: 1, omittingEmptySubsequences: false)
        let digits = { (text: Substring) in !text.isEmpty && text.allSatisfy { ("0"..."9").contains($0) } }
        guard parts.count == 2, parts[0].first == "S",
              digits(parts[0].dropFirst()), digits(parts[1]),
              let season = Int(parts[0].dropFirst()), let episode = Int(parts[1])
        else { return nil }
        self.init(season: season, episode: episode)
    }

    var short: String { String(localized: "S\(season) E\(episode)") }

    /// The episode alone, for the end of a range in one season: "E8".
    var episodeOnly: String { String(localized: "E\(episode)") }

    var spoken: String { String(localized: "season \(season), episode \(episode)") }

    /// "S2 E1–E8" in one season, "S2 E9–S3 E2" across two.
    func range(to last: EpisodePlace) -> String {
        short + "–" + (last.season == season ? last.episodeOnly : last.short) // not copy
    }

    static func short(_ code: String) -> String { EpisodePlace(code: code)?.short ?? code }
    static func spoken(_ code: String) -> String { EpisodePlace(code: code)?.spoken ?? code }
}
