package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.tracking.domain.EpisodeWatch;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What to watch next, across every series a user has something left to watch in.
 *
 * <p>This lives on the server rather than in each app for two reasons. It would
 * otherwise be one progress request per series on the screen the app opens to;
 * and the rule for what counts as "next" is real product logic — aired only,
 * specials excluded, and sensible when someone has marked S03E05 without
 * touching seasons one and two. Implemented twice, the two apps would
 * eventually disagree about which episode is next, which is the single thing
 * this product cannot get wrong.
 */
@Service
public class UpNextService {

    /** An evening's worth: how far a widget can go on without an answer. */
    private static final int FOLLOWING = 3;

    private final WatchlistItemRepository items;
    private final EpisodeRepository episodes;
    private final EpisodeWatchRepository episodeWatches;

    public UpNextService(WatchlistItemRepository items,
                         EpisodeRepository episodes,
                         EpisodeWatchRepository episodeWatches) {
        this.items = items;
        this.episodes = episodes;
        this.episodeWatches = episodeWatches;
    }

    /**
     * One entry per series with something to play, most recently watched
     * first.
     *
     * <p>That is every series somebody is part-way through, and every series
     * they have as Watched that has aired something since (#401): Watched
     * means "finished everything aired", and a weekly series somebody is
     * caught up on is Watched six days out of seven. Leaving those out sent
     * the next episode of every series people follow most closely to nowhere
     * but the calendar.
     *
     * <p>A series with nothing left to watch is omitted rather than returned
     * with a null episode: the screen is a list of things to play, and a row
     * that cannot be played does not belong on it.
     */
    @Transactional(readOnly = true)
    public List<UpNext> forUser(Long userId, int limit) {
        List<WatchlistItem> watching = items.findByUserIdAndStatus(userId, WatchStatus.WATCHING);
        Map<Long, Episode> returned = newEpisodesOfWatchedSeries(userId);
        if (watching.isEmpty() && returned.isEmpty()) {
            return List.of();
        }

        List<Long> titleIds = new ArrayList<>(returned.keySet());
        for (WatchlistItem item : watching) {
            titleIds.add(item.getTitle().getId());
        }

        // Three queries for the whole screen, whatever the number of series.
        Map<Long, SeriesProgressCounts> progress = new HashMap<>();
        for (SeriesProgressCounts counts : episodes.progressForTitles(userId, titleIds)) {
            progress.put(counts.titleId(), counts);
        }
        Map<Long, Instant> lastWatched = new HashMap<>();
        for (Object[] row : episodeWatches.findLastWatchedAt(userId, titleIds)) {
            lastWatched.put((Long) row[0], (Instant) row[1]);
        }

        // What each entry is ranked by: when the series was last watched.
        Map<UpNext, Instant> rank = new IdentityHashMap<>();
        List<UpNext> result = new ArrayList<>();
        for (WatchlistItem item : watching) {
            Title title = item.getTitle();
            // What to watch next, by the rule NextEpisode keeps for both screens.
            List<Episode> aired = episodes.findAiredByTitleId(title.getId());
            List<EpisodeWatch> watches = episodeWatches.findByUserIdAndTitleId(userId, title.getId());
            Episode next = NextEpisode.of(aired, watches);
            if (next == null) {
                continue;
            }
            UpNext entry = entry(title, next, NextEpisode.after(aired, watches, next, FOLLOWING), progress, lastWatched);
            rank.put(entry, entry.lastWatchedAt() == null ? Instant.EPOCH : entry.lastWatchedAt());
            result.add(entry);
        }
        for (Episode next : returned.values()) {
            Long titleId = next.getTitle().getId();
            List<Episode> following = NextEpisode.after(episodes.findAiredByTitleId(titleId),
                    episodeWatches.findByUserIdAndTitleId(userId, titleId), next, FOLLOWING);
            UpNext entry = entry(next.getTitle(), next, following, progress, lastWatched);
            // A series that came back is news the day its episode airs, however
            // long ago the last one was watched: ranked by that day, or it
            // would sit under everything else, or fall off the end of the list.
            Instant aired = next.getAirDate().atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant watched = entry.lastWatchedAt();
            rank.put(entry, watched != null && watched.isAfter(aired) ? watched : aired);
            result.add(entry);
        }

        // Most recently watched first: the series someone is actively bingeing
        // is the one they want at the top. Never-started series sort last,
        // rather than being ordered arbitrarily among themselves.
        result.sort(Comparator.comparing((UpNext entry) -> rank.get(entry)).reversed());

        return result.size() > limit ? result.subList(0, limit) : result;
    }

    /**
     * The first new episode of each series somebody has as Watched, by title
     * id: see {@link EpisodeRepository#findNewEpisodesOfWatchedSeries}. Empty
     * for nearly everybody nearly always, at the cost of one query.
     */
    private Map<Long, Episode> newEpisodesOfWatchedSeries(Long userId) {
        // One row per series: its first new episode in broadcast order.
        Map<Long, Long> firstByTitle = new LinkedHashMap<>();
        for (EpisodeRepository.NewEpisode row : episodes.findNewEpisodesOfWatchedSeries(userId)) {
            firstByTitle.putIfAbsent(row.getTitleId(), row.getEpisodeId());
        }
        if (firstByTitle.isEmpty()) {
            return Map.of();
        }
        Map<Long, Episode> byId = new HashMap<>();
        for (Episode episode : episodes.findWithTitleByIdIn(firstByTitle.values())) {
            byId.put(episode.getId(), episode);
        }
        Map<Long, Episode> result = new LinkedHashMap<>();
        firstByTitle.forEach((titleId, episodeId) -> {
            Episode episode = byId.get(episodeId);
            if (episode != null) {
                result.put(titleId, episode);
            }
        });
        return result;
    }

    private static UpNext entry(Title title, Episode next, List<Episode> following,
                                Map<Long, SeriesProgressCounts> progress, Map<Long, Instant> lastWatched) {
        SeriesProgressCounts counts = progress.get(title.getId());
        return new UpNext(
                title,
                next,
                following,
                counts == null ? 0 : (int) counts.watchedEpisodes(),
                counts == null ? 0 : (int) counts.airedEpisodes(),
                lastWatched.get(title.getId()));
    }

    /**
     * @param following     what comes after {@code nextEpisode} once that has
     *                      been watched, a few at most
     * @param lastWatchedAt null when the series has been added but never
     *                      watched, which is why it is not part of the sort key
     *                      directly
     */
    public record UpNext(
            Title title,
            Episode nextEpisode,
            List<Episode> following,
            int watchedEpisodes,
            int airedEpisodes,
            Instant lastWatchedAt) {
    }
}
