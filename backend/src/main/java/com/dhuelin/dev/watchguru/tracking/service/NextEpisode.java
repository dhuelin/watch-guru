package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.tracking.domain.EpisodeWatch;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Which episode of a series somebody watches next. One rule, used by Up Next
 * and by a series' own progress, so the two can never disagree.
 *
 * <p>The episode after the one watched most recently, in broadcast order.
 * This used to be the first unwatched episode, full stop, and that is wrong
 * as soon as a history is incomplete -- which every synced or imported one
 * is: somebody whose Plex server only remembers seasons four and five was
 * offered S01E01 of a series they are half-way through. It is also not how
 * people watch: whoever just finished S05E03 means to watch S05E04, and a
 * gap they left in season two is theirs to go back for.
 *
 * <p>When the newest watch is the latest aired episode, there is nothing
 * next: whoever finished the finale is caught up, and offering S01E01 because
 * a synced history does not reach back to it was the bug. When the newest
 * watch has only watched episodes after it, the first gap after it is not
 * there either, so the first gap anywhere is next. Specials are skipped
 * throughout: optional viewing, and never the next episode of a series
 * somebody is working through.
 */
public final class NextEpisode {

    private NextEpisode() {
    }

    /**
     * @param aired   every aired episode, in broadcast order
     * @param watches the user's watches of this series
     * @return the next episode, or null when every aired one is watched or the
     *         latest aired episode was the last one watched
     */
    public static Episode of(List<Episode> aired, Collection<EpisodeWatch> watches) {
        Map<Long, Instant> watchedAt = new HashMap<>();
        for (EpisodeWatch watch : watches) {
            // An undated tick (#168) counts as long ago: any dated watch is
            // more recent, and among undated ones the later episode wins.
            Instant at = watch.getWatchedAt() == null ? Instant.EPOCH : watch.getWatchedAt();
            watchedAt.merge(watch.getEpisode().getId(), at,
                    (a, b) -> a.isAfter(b) ? a : b);
        }

        // The latest watch decides where somebody is. Two at the same moment
        // (a season marked at once) count the later episode as where they are.
        int latest = -1;
        Instant latestAt = null;
        for (int i = 0; i < aired.size(); i++) {
            Episode episode = aired.get(i);
            if (isSpecial(episode)) {
                continue;
            }
            Instant at = watchedAt.get(episode.getId());
            if (at != null && (latestAt == null || !at.isBefore(latestAt))) {
                latest = i;
                latestAt = at;
            }
        }

        boolean anyAfter = false;
        for (int i = latest + 1; i < aired.size(); i++) {
            Episode episode = aired.get(i);
            if (isSpecial(episode)) {
                continue;
            }
            anyAfter = true;
            if (!watchedAt.containsKey(episode.getId())) {
                return episode;
            }
        }
        if (latest >= 0 && !anyAfter) {
            return null;
        }
        for (Episode episode : aired) {
            if (!isSpecial(episode) && !watchedAt.containsKey(episode.getId())) {
                return episode;
            }
        }
        return null;
    }

    private static boolean isSpecial(Episode episode) {
        return episode.getSeasonNumber() == null || episode.getSeasonNumber() == 0;
    }
}
