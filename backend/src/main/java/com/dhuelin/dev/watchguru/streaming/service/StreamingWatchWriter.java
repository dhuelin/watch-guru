package com.dhuelin.dev.watchguru.streaming.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.UnwatchedMarkRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.SameViewing;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Writes the watch a linked service reported, in a transaction of its own.
 *
 * <p>Shared by every such service -- a Plex scrobble and a Trakt history entry
 * are the same claim once matched, and a second copy of this would be a second
 * place for the library entry, the rewatch flag and the series status to drift.
 *
 * <p>Its own bean for the same mechanical reason as {@code ImportWriter}: a
 * call between two methods of one bean never passes through the proxy, so the
 * new transaction has to start in a different object. It matters here because
 * a duplicate arrival ends in a unique-index violation, and a violation inside
 * the caller's transaction would take the sync-run record down with it -- the
 * record whose whole job is to say what happened.
 */
@Service
public class StreamingWatchWriter {

    private final WatchlistService watchlist;
    private final WatchlistItemRepository items;
    private final TitleRepository titles;
    private final EpisodeRepository episodes;
    private final EpisodeWatchRepository episodeWatches;
    private final WatchEventRepository watchEvents;
    private final UnwatchedMarkRepository unwatched;
    private final SameViewing sameViewing;

    public StreamingWatchWriter(WatchlistService watchlist,
                           WatchlistItemRepository items,
                           TitleRepository titles,
                           EpisodeRepository episodes,
                           EpisodeWatchRepository episodeWatches,
                           WatchEventRepository watchEvents,
                           UnwatchedMarkRepository unwatched,
                           SameViewing sameViewing) {
        this.unwatched = unwatched;
        this.sameViewing = sameViewing;
        this.watchlist = watchlist;
        this.items = items;
        this.titles = titles;
        this.episodes = episodes;
        this.episodeWatches = episodeWatches;
        this.watchEvents = watchEvents;
    }

    /** What {@link #write(AppUser, MatchedRow, Long, Instant, boolean)} did. */
    public enum Outcome {
        WRITTEN,
        /** Left alone: already watched, and the caller only fills gaps. */
        ALREADY_WATCHED,
        /**
         * Left alone: this viewing is already recorded, by another source or
         * by the person (#409).
         */
        SAME_VIEWING,
        /** Left alone: the person unwatched it after this viewing (#187). */
        UNWATCHED_BY_USER,
        /** The title or episode could not be placed in the catalogue. */
        NOT_PLACED
    }

    /**
     * @param serviceId the service's row in {@code streaming_service}, so the
     *                  event can say where it came from and the statistics
     *                  screen can count it
     * @return what happened; only {@link Outcome#WRITTEN} wrote anything
     * @throws org.springframework.dao.DataIntegrityViolationException when this
     *         viewing is already recorded -- the unique index on (user, origin,
     *         origin_ref) is what makes a replayed delivery a no-op
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome write(AppUser user, MatchedRow row, Long serviceId, Instant watchedAt) {
        return write(user, row, serviceId, watchedAt, false);
    }

    /**
     * As above, optionally only filling gaps.
     *
     * @param onlyIfUnwatched leave an episode or film that is already watched
     *                        alone instead of recording a rewatch. A full
     *                        re-read of years of history meets every episode
     *                        the person ticked by hand, and each of those is
     *                        the same viewing, not a second one (#187)
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome write(AppUser user, MatchedRow row, Long serviceId, Instant watchedAt,
                         boolean onlyIfUnwatched) {
        Title title = titles.findById(row.titleId()).orElse(null);
        if (title == null) {
            return Outcome.NOT_PLACED;
        }

        Episode episode = null;
        if (row.episodeId() != null) {
            episode = episodes.findById(row.episodeId()).orElse(null);
            if (episode == null || !episode.getTitle().getId().equals(title.getId())) {
                return Outcome.NOT_PLACED;
            }
        } else if (row.row().isEpisode() || title.getTitleType() == TitleType.TV_SERIES) {
            // An episode the catalogue could not place is not "watched the
            // series". Reported by the caller instead.
            return Outcome.NOT_PLACED;
        }

        // Before anything is asked: what somebody else is just recording about
        // this title must count here (#499).
        items.lockPlace(user.getId(), title.getId());

        // Only the person unwatches, and what they unwatched stays so: a
        // viewing from before that is the one they removed (#187).
        if (watchedAt != null && unwatched.removed(user.getId(), title.getId(),
                episode == null ? null : episode.getId(), watchedAt)) {
            return Outcome.UNWATCHED_BY_USER;
        }

        if (onlyIfUnwatched && (episode != null
                // An undated tick (#168) is no viewing yet: a full sync gives it its date.
                ? episodeWatches.findByUserIdAndEpisodeId(user.getId(), episode.getId())
                        .filter(watch -> watch.getWatchedAt() != null).isPresent()
                : watchEvents.existsByUserIdAndTitleIdAndEpisodeIsNull(user.getId(), title.getId()))) {
            return Outcome.ALREADY_WATCHED;
        }

        // One evening reaches us from every service that saw it, and from
        // the person who ticked it: recorded once (#409).
        if (sameViewing.reported(user.getId(), title.getId(), episode == null ? null : episode.getId(),
                watchedAt, serviceId)) {
            return Outcome.SAME_VIEWING;
        }

        // A watch event for a title that is not in the library is history with
        // no home: someone who starts a new series elsewhere should find it in
        // their library afterwards, not only in their statistics.
        items.findByUserIdAndTitleId(user.getId(), title.getId())
                .orElseGet(() -> {
                    WatchlistItem fresh = new WatchlistItem(user, title, WatchStatus.WATCHING);
                    fresh.setOrigin(WatchOrigin.STREAMING_SYNC);
                    fresh.setOriginRef(row.row().sourceRef());
                    return items.save(fresh);
                });

        if (episode != null) {
            watchlist.logEpisodeWatched(user.getId(), episode.getId(), watchedAt, serviceId,
                    WatchOrigin.STREAMING_SYNC, row.row().sourceRef());
        } else {
            watchlist.logMovieWatched(user.getId(), title.getId(), watchedAt, serviceId,
                    WatchOrigin.STREAMING_SYNC, row.row().sourceRef());
        }
        return Outcome.WRITTEN;
    }
}
