package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository.AiredEpisode;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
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
        Map<Long, EpisodeRepository.NewEpisode> returned = newEpisodesOfWatchedSeries(userId);
        if (watching.isEmpty() && returned.isEmpty()) {
            return List.of();
        }

        List<Long> titleIds = new ArrayList<>(returned.keySet());
        Map<Long, Long> itemIds = new HashMap<>();
        returned.forEach((titleId, row) -> itemIds.put(titleId, row.getItemId()));
        for (WatchlistItem item : watching) {
            titleIds.add(item.getTitle().getId());
            itemIds.put(item.getTitle().getId(), item.getId());
        }

        // The same few queries for the whole screen, whatever the number of
        // series (#450): the apps ask for it every two minutes. Which episode
        // is next needs only its place, so of a long series no more is read.
        Map<Long, List<AiredEpisode>> aired = new HashMap<>();
        for (AiredEpisode episode : episodes.findAiredByTitleIds(titleIds)) {
            aired.computeIfAbsent(episode.titleId(), id -> new ArrayList<>()).add(episode);
        }
        Map<Long, Map<Long, Instant>> watchedAt = new HashMap<>();
        for (Object[] row : episodeWatches.findWatchTimes(userId, titleIds)) {
            NextEpisode.noteWatch(watchedAt.computeIfAbsent((Long) row[0], id -> new HashMap<>()),
                    (Long) row[1], (Instant) row[2]);
        }

        // By the rule NextEpisode keeps for every screen.
        Map<Long, AiredEpisode> next = new LinkedHashMap<>();
        for (WatchlistItem item : watching) {
            Long titleId = item.getTitle().getId();
            AiredEpisode episode = NextEpisode.of(aired.getOrDefault(titleId, List.of()),
                    AiredEpisode::id, AiredEpisode::seasonNumber, watchedAt.getOrDefault(titleId, Map.of()));
            if (episode != null) {
                next.put(titleId, episode);
            }
        }
        returned.forEach((titleId, row) -> aired.getOrDefault(titleId, List.of()).stream()
                .filter(episode -> episode.id().equals(row.getEpisodeId())).findFirst()
                .ifPresent(episode -> next.put(titleId, episode)));
        if (next.isEmpty()) {
            return List.of();
        }

        Map<Long, Episode> loaded = load(next.values());
        Map<Long, Instant> lastWatched = new HashMap<>();
        for (Object[] row : episodeWatches.findLastWatchedAt(userId, next.keySet())) {
            lastWatched.put((Long) row[0], (Instant) row[1]);
        }

        // What each series is ranked by: when it was last watched. One that
        // came back is news the day its episode airs, however long ago the
        // last one was watched: ranked by that day, or it would sit under
        // everything else, or fall off the end of the list.
        Map<Long, Instant> rank = new HashMap<>();
        next.forEach((titleId, episode) -> {
            // Null too when every watch is undated, as after setting a whole
            // series to Watched.
            Instant watched = lastWatched.get(titleId);
            Instant at = watched == null ? Instant.EPOCH : watched;
            if (returned.containsKey(titleId)) {
                Instant airedAt = loaded.get(episode.id()).getAirDate().atStartOfDay(ZoneOffset.UTC).toInstant();
                at = at.isAfter(airedAt) ? at : airedAt;
            }
            rank.put(titleId, at);
        });

        // Most recently watched first: the series someone is actively bingeing
        // is the one they want at the top. Never-started series sort last,
        // rather than being ordered arbitrarily among themselves.
        List<Long> shown = next.keySet().stream()
                .sorted(Comparator.comparing((Long titleId) -> rank.get(titleId)).reversed())
                .limit(limit)
                .toList();

        Map<Long, List<AiredEpisode>> following = new HashMap<>();
        for (Long titleId : shown) {
            following.put(titleId, NextEpisode.after(aired.get(titleId), AiredEpisode::id,
                    AiredEpisode::seasonNumber, watchedAt.getOrDefault(titleId, Map.of()), next.get(titleId),
                    FOLLOWING));
        }
        loaded.putAll(load(following.values().stream().flatMap(List::stream).toList()));
        Map<Long, SeriesProgressCounts> progress = new HashMap<>();
        for (SeriesProgressCounts counts : episodes.progressForTitles(userId, shown)) {
            progress.put(counts.titleId(), counts);
        }

        return shown.stream().map(titleId -> {
            Episode episode = loaded.get(next.get(titleId).id());
            SeriesProgressCounts counts = progress.get(titleId);
            return new UpNext(
                    episode.getTitle(),
                    itemIds.get(titleId),
                    episode,
                    following.get(titleId).stream().map(later -> loaded.get(later.id())).toList(),
                    counts == null ? 0 : (int) counts.watchedEpisodes(),
                    counts == null ? 0 : (int) counts.airedEpisodes(),
                    lastWatched.get(titleId));
        }).toList();
    }

    /** The episodes themselves, with their series, by id. */
    private Map<Long, Episode> load(Collection<AiredEpisode> places) {
        Map<Long, Episode> byId = new HashMap<>();
        if (!places.isEmpty()) {
            for (Episode episode : episodes.findWithTitleByIdIn(places.stream().map(AiredEpisode::id).toList())) {
                byId.put(episode.getId(), episode);
            }
        }
        return byId;
    }

    /**
     * The first new episode of each series somebody has as Watched, by title
     * id: see {@link EpisodeRepository#findNewEpisodesOfWatchedSeries}. Empty
     * for nearly everybody nearly always, at the cost of one query.
     */
    private Map<Long, EpisodeRepository.NewEpisode> newEpisodesOfWatchedSeries(Long userId) {
        // One row per series: its first new episode in broadcast order.
        Map<Long, EpisodeRepository.NewEpisode> firstByTitle = new LinkedHashMap<>();
        for (EpisodeRepository.NewEpisode row : episodes.findNewEpisodesOfWatchedSeries(userId)) {
            firstByTitle.putIfAbsent(row.getTitleId(), row);
        }
        return firstByTitle;
    }

    /**
     * @param libraryItemId the series' entry in the caller's library
     * @param following     what comes after {@code nextEpisode} once that has
     *                      been watched, a few at most
     * @param lastWatchedAt null when the series has been added but never
     *                      watched, which is why it is not part of the sort key
     *                      directly
     */
    public record UpNext(
            Title title,
            Long libraryItemId,
            Episode nextEpisode,
            List<Episode> following,
            int watchedEpisodes,
            int airedEpisodes,
            Instant lastWatchedAt) {
    }
}
