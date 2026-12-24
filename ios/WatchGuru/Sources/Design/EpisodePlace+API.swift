import WatchGuruAPI

extension EpisodeResponse {
    /// Where this episode sits, to show and to hear (#347).
    var place: EpisodePlace { EpisodePlace(season: seasonNumber, episode: episodeNumber) }
}
