package com.dhuelin.dev.watchguru.tracking.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.catalog.service.CatalogService;
import com.dhuelin.dev.watchguru.catalog.translation.CatalogText;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.streaming.domain.StreamingService;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.EpisodeWatch;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.UnwatchedMarkRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Watchlist membership, status changes, and recording what was watched. */
@Service
public class WatchlistService {

    private final WatchlistItemRepository items;
    private final AppUserRepository users;
    private final TitleRepository titles;
    private final EpisodeRepository episodes;
    private final EpisodeWatchRepository episodeWatches;
    private final WatchEventRepository watchEvents;
    private final StreamingServiceRepository services;
    private final CatalogService catalog;
    private final CatalogText text;
    private final UnwatchedMarkRepository unwatched;

    public WatchlistService(WatchlistItemRepository items,
                            AppUserRepository users,
                            TitleRepository titles,
                            EpisodeRepository episodes,
                            EpisodeWatchRepository episodeWatches,
                            WatchEventRepository watchEvents,
                            StreamingServiceRepository services,
                            CatalogService catalog,
                            CatalogText text,
                            UnwatchedMarkRepository unwatched) {
        this.unwatched = unwatched;
        this.items = items;
        this.users = users;
        this.titles = titles;
        this.episodes = episodes;
        this.episodeWatches = episodeWatches;
        this.watchEvents = watchEvents;
        this.services = services;
        this.catalog = catalog;
        this.text = text;
    }

    public Page<WatchlistItem> list(Long userId, WatchStatus status, Pageable pageable) {
        return status == null
                ? items.findByUserId(userId, pageable)
                : items.findByUserIdAndStatus(userId, status, pageable);
    }

    /**
     * Adds a title identified by its provider id, importing the catalog entry
     * first. Re-adding an existing item is a no-op rather than an error, so the
     * endpoint is safe to retry.
     */
    @Transactional
    public WatchlistItem add(Long userId, TitleType titleType, long providerId, WatchStatus status) {
        return addOrFind(userId, titleType, providerId, status).item();
    }

    /** An entry, and whether this call made it or it was there already. */
    public record Added(WatchlistItem item, boolean created) {
    }

    /** {@link #add}, for a caller that may take the entry back out and must not take somebody else's. */
    @Transactional
    public Added addOrFind(Long userId, TitleType titleType, long providerId, WatchStatus status) {
        AppUser user = requireUser(userId);
        Title title = catalog.importTitle(titleType, providerId);
        items.lockPlace(userId, title.getId());

        return items.findByUserIdAndTitleId(userId, title.getId())
                .map(there -> new Added(there, false))
                .orElseGet(() -> new Added(items.save(new WatchlistItem(user, title, status)), true));
    }

    /**
     * Puts a title on the Watchlist for a provider's watchlist sync (#305).
     *
     * <p>Only when the title is not in the library at all: a title already
     * there keeps whatever status it has, so a sync never moves something
     * watched back to the Watchlist.
     *
     * @param originRef where it came from, such as {@code trakt:watchlist}
     * @return true when an entry was created
     */
    @Transactional
    public boolean addFromSync(Long userId, TitleType titleType, long tmdbId, String originRef) {
        AppUser user = requireUser(userId);
        Title title = catalog.importTitle(titleType, tmdbId);
        items.lockPlace(userId, title.getId());
        if (items.findByUserIdAndTitleId(userId, title.getId()).isPresent()) {
            return false;
        }
        WatchlistItem item = new WatchlistItem(user, title, WatchStatus.WATCHLIST);
        item.setOrigin(WatchOrigin.STREAMING_SYNC);
        item.setOriginRef(originRef);
        items.save(item);
        return true;
    }

    /**
     * Takes a title off the Watchlist for a provider's watchlist sync (#305),
     * only while it is still on the Watchlist: a title started or watched
     * since is left exactly as it is.
     *
     * @return true when an entry was removed
     */
    @Transactional
    public boolean removeFromSync(Long userId, TitleType titleType, long tmdbId) {
        return titles.findByTmdbIdAndTitleType(tmdbId, titleType)
                .flatMap(title -> items.findByUserIdAndTitleId(userId, title.getId()))
                // As it is once a change of the person's at this moment is in.
                .filter(this::inTurn)
                .filter(item -> item.getStatus() == WatchStatus.WATCHLIST)
                .map(item -> {
                    items.delete(item);
                    return true;
                })
                .orElse(false);
    }

    /** Loads one item, scoped to the owning user. */
    @Transactional(readOnly = true)
    public WatchlistItem get(Long userId, Long itemId) {
        return requireItem(userId, itemId);
    }

    @Transactional
    public WatchlistItem updateStatus(Long userId, Long itemId, WatchStatus status) {
        WatchlistItem item = requireItemInTurn(userId, itemId);
        item.transitionTo(status);
        return items.save(item);
    }

    /** @param rating 0 to 10, or null to remove the rating */
    @Transactional
    public WatchlistItem rate(Long userId, Long itemId, BigDecimal rating) {
        WatchlistItem item = requireItemInTurn(userId, itemId);
        item.setUserRating(rating);
        return items.save(item);
    }

    @Transactional
    public WatchlistItem setNotes(Long userId, Long itemId, String notes) {
        WatchlistItem item = requireItemInTurn(userId, itemId);
        item.setNotes(notes);
        return items.save(item);
    }

    @Transactional
    public void remove(Long userId, Long itemId) {
        WatchlistItem item = requireItem(userId, itemId);
        // One that goes at this very moment is answered like one that is gone.
        items.delete(items.lockAndRefresh(item) ? item : requireItem(userId, itemId));
    }

    /**
     * Records a movie viewing. A second call for the same movie is recorded as
     * a rewatch rather than being rejected.
     */
    @Transactional
    public WatchEvent logMovieWatched(Long userId, Long titleId, Instant watchedAt, Long serviceId) {
        return logMovieWatched(userId, titleId, watchedAt, serviceId, (String) null);
    }

    /**
     * Logs a film the user says they watched, once per {@code clientRef}.
     *
     * <p>An app that queues a viewing made on a train cannot tell "the server
     * never saw it" from "the server saw it and the reply was lost", so it has
     * to be safe to send twice. Neither this nor the episode log is naturally
     * idempotent -- a second call is a *rewatch*, which is a real thing users
     * do -- so the app says which viewing it means and a replay of that
     * reference returns the event already filed instead of inventing a second
     * viewing of the same film.
     */
    @Transactional
    public WatchEvent logMovieWatched(Long userId, Long titleId, Instant watchedAt, Long serviceId,
                                      String clientRef) {
        WatchEvent alreadyFiled = alreadyFiled(userId, clientRef);
        return alreadyFiled != null
                ? alreadyFiled
                : logMovieWatched(userId, titleId, watchedAt, serviceId, WatchOrigin.MANUAL, clientRef);
    }

    /**
     * As above, but recording where the record came from.
     *
     * <p>The pair matters for imports and only for imports: {@code origin_ref}
     * is covered by a unique index, so re-importing the same export writes
     * nothing the second time however carefully or carelessly the caller
     * checked first.
     */
    @Transactional
    public WatchEvent logMovieWatched(Long userId, Long titleId, Instant watchedAt, Long serviceId,
                                      WatchOrigin origin, String originRef) {
        AppUser user = requireUser(userId);
        Title title = titles.findById(titleId)
                .orElseThrow(() -> NotFoundException.of("Title", titleId));

        if (title.getTitleType() == TitleType.TV_SERIES) {
            // A viewing of a series is one of an episode (#445).
            // A 4xx: the apps' queues drop what the server will never take.
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "title " + titleId + " is a series; log its episodes");
        }

        items.lockPlace(userId, titleId);
        Instant when = watchedAt == null ? Instant.now() : watchedAt;
        WatchEvent oldest = watchEvents
                .findFirstByUserIdAndTitleIdAndEpisodeIsNullOrderByWatchedAtAscIdAsc(userId, titleId).orElse(null);

        WatchEvent event = new WatchEvent(user, title, when);
        event.setMinutesWatched(title.getRuntimeMinutes());
        event.setRewatch(oldest != null && !nowFirst(when, oldest));
        event.setStreamingService(resolveService(serviceId));
        event.setOrigin(origin);
        event.setOriginRef(originRef);
        watchEvents.save(event);

        // In turn: a tap beside a sync of the same film both write the entry.
        WatchlistItem item = items.findByUserIdAndTitleId(userId, titleId).filter(this::inTurn).orElse(null);
        if (item == null && origin == WatchOrigin.MANUAL && title.getTitleType() == TitleType.MOVIE) {
            // Somebody who logs a film by hand means to keep track of it: it
            // belongs under Watched, not only in History (#407). A sync or an
            // import makes its own entry before it gets here.
            item = new WatchlistItem(user, title, WatchStatus.COMPLETED);
        }
        if (item == null) {
            return event;
        }
        if (setAside(item) && !outweighsSettingAside(origin, event.getWatchedAt(), item)) {
            return event;
        }
        if (item.getId() == null || origin == WatchOrigin.MANUAL || item.getStatus() != WatchStatus.COMPLETED) {
            // A sync replaying a film already Watched leaves it as it is, so
            // the date it was finished stays the person's own (#187).
            item.transitionTo(WatchStatus.COMPLETED);
            items.save(item);
        }

        return event;
    }

    /**
     * Records an episode viewing: updates current progress, appends a history
     * event, and advances the watchlist status.
     */
    @Transactional
    public WatchEvent logEpisodeWatched(Long userId, Long episodeId, Instant watchedAt, Long serviceId) {
        return logEpisodeWatched(userId, episodeId, watchedAt, serviceId, (String) null);
    }

    /**
     * Logs an episode, once per {@code clientRef}; see
     * {@link #logMovieWatched(Long, Long, Instant, Long, String)}.
     *
     * <p>The check comes before anything is written, which matters more here
     * than for a film: this method also moves the episode's last-watched date
     * and bumps its count, and a replay that fell over on the unique index
     * afterwards would leave both changed by a viewing it then refused to
     * record.
     */
    @Transactional
    public WatchEvent logEpisodeWatched(Long userId, Long episodeId, Instant watchedAt, Long serviceId,
                                        String clientRef) {
        WatchEvent alreadyFiled = alreadyFiled(userId, clientRef);
        if (alreadyFiled != null) {
            return alreadyFiled;
        }
        Instant when = watchedAt == null ? Instant.now() : watchedAt;
        WatchEvent reported = reportedAlready(userId, episodeId, when);
        return reported != null
                ? reported
                : logEpisodeWatched(userId, episodeId, when, serviceId, WatchOrigin.MANUAL, clientRef);
    }

    /**
     * The viewing a linked service has already recorded for this tick, or null
     * (#693).
     *
     * <p>The apps offer a tick only on an episode they show as unwatched. So
     * one that arrives within {@link SameViewing#WINDOW} of a service's
     * viewing comes from a screen that has not reloaded, or was made offline:
     * it means that viewing, not a rewatch. The service's stays, with its
     * time. The tick still counts as something the person did, so it adds the
     * series to the library and takes it off hold like any other.
     */
    private WatchEvent reportedAlready(Long userId, Long episodeId, Instant when) {
        Title title = episodes.findById(episodeId)
                .orElseThrow(() -> NotFoundException.of("Episode", episodeId)).getTitle();
        // Before looking: a report of the same moment is written under this lock.
        items.lockPlace(userId, title.getId());
        WatchEvent reported = watchEvents
                .findFirstByUserIdAndEpisodeIdAndOriginAndWatchedAtBetweenOrderByWatchedAtDescIdDesc(
                        userId, episodeId, WatchOrigin.STREAMING_SYNC,
                        when.minus(SameViewing.WINDOW), when.plus(SameViewing.WINDOW))
                .orElse(null);
        if (reported != null) {
            advanceSeriesStatus(userId, title, WatchOrigin.MANUAL, reported.getEpisode(), when);
        }
        return reported;
    }

    /**
     * Whether a viewing at this time comes before the oldest one there is,
     * which then becomes the rewatch: a history that arrives newest first
     * (Trakt, a file) writes the first viewing last (#509).
     */
    private boolean nowFirst(Instant when, WatchEvent oldest) {
        if (!when.isBefore(oldest.getWatchedAt())) {
            return false;
        }
        oldest.setRewatch(true);
        watchEvents.save(oldest);
        return true;
    }

    /**
     * The manual event already filed under this reference, or null.
     *
     * <p>Scoped to {@link WatchOrigin#MANUAL} so a client cannot collide with,
     * or reach, a reference a media server or an import owns.
     */
    private WatchEvent alreadyFiled(Long userId, String clientRef) {
        return clientRef == null ? null
                : watchEvents.findByUserIdAndOriginAndOriginRef(userId, WatchOrigin.MANUAL, clientRef)
                        .orElse(null);
    }

    /** As above, recording where the record came from; see the movie variant. */
    @Transactional
    public WatchEvent logEpisodeWatched(Long userId, Long episodeId, Instant watchedAt, Long serviceId,
                                        WatchOrigin origin, String originRef) {
        AppUser user = requireUser(userId);
        Episode episode = episodes.findById(episodeId)
                .orElseThrow(() -> NotFoundException.of("Episode", episodeId));
        Instant when = watchedAt == null ? Instant.now() : watchedAt;

        items.lockPlace(userId, episode.getTitle().getId());
        EpisodeWatch existing = episodeWatches.findByUserIdAndEpisodeId(userId, episodeId).orElse(null);
        // An undated tick (a series set to Watched, #168) is replaced by the
        // first dated viewing rather than counted beside it: it is the same
        // viewing, now with a date. So it is not a rewatch, the count stays
        // at one, and deleting that viewing later unticks the episode, the
        // same as for any episode with a single viewing.
        boolean undated = existing != null && existing.getWatchedAt() == null;
        boolean rewatch = existing != null && !undated;
        if (undated) {
            existing.setWatchedAt(when);
            episodeWatches.save(existing);
        } else if (existing == null) {
            episodeWatches.save(new EpisodeWatch(user, episode, when));
        } else {
            existing.markWatchedAgain(when);
            episodeWatches.save(existing);
        }

        WatchEvent event = WatchEvent.forEpisode(user, episode, when);
        WatchEvent oldest = rewatch ? watchEvents
                .findFirstByUserIdAndEpisodeIdOrderByWatchedAtAscIdAsc(userId, episodeId).orElse(null) : null;
        event.setRewatch(rewatch && (oldest == null || !nowFirst(when, oldest)));
        event.setStreamingService(resolveService(serviceId));
        event.setOrigin(origin);
        event.setOriginRef(originRef);
        watchEvents.save(event);

        advanceSeriesStatus(userId, episode.getTitle(), origin, episode, when);
        return event;
    }

    /**
     * Moves a series to WATCHING, or to COMPLETED once every aired episode has
     * been seen. Keeps the list status truthful without the user maintaining it.
     *
     * <p>A series the person has as Watched is only reopened by something
     * they did, or by a sync bringing an episode that first aired after they
     * finished it (a new season watched on Plex belongs in Up Next). Anything
     * else a sync, a webhook or an import brings -- a rewatch, a full sync
     * replaying old history, a special, an episode of a series set to Watched
     * without ticking its episodes -- never takes a title out of Watched
     * (#187). Nor does it bring back what the person put on hold or dropped,
     * see {@link #outweighsSettingAside}.
     *
     * <p>A series that is not in the library yet is added by the first
     * episode somebody marks by hand (#407). Marking an episode is the most
     * natural way to start tracking a series found in Search, and without an
     * entry the viewing reached History and Statistics while Up Next and the
     * Library knew nothing of the series. A sync or an import makes its own
     * entry before it gets here, so for those nothing changes.
     *
     * <p>"Every aired episode" is the main run: specials are optional
     * viewing, so they neither hold a series back from Watched nor complete
     * it early, the same as for progress and Up Next.
     *
     * @param episode   the episode just logged, or null for a bulk mark
     * @param watchedAt when it was watched
     */
    private void advanceSeriesStatus(Long userId, Title title, WatchOrigin origin, Episode episode,
                                     Instant watchedAt) {
        WatchlistItem item = items.findByUserIdAndTitleId(userId, title.getId()).filter(this::inTurn).orElse(null);
        if (item == null) {
            if (origin != WatchOrigin.MANUAL) {
                return;
            }
            item = new WatchlistItem(requireUser(userId), title, WatchStatus.WATCHING);
        }
        // Asked of the entry as it is now, under its lock: a series set to
        // Watched a moment ago must not be reopened by a sync that read it
        // before.
        if (origin != WatchOrigin.MANUAL && item.getStatus() == WatchStatus.COMPLETED
                && !airedAfterFinishing(episode, item)) {
            return;
        }
        if (setAside(item) && !outweighsSettingAside(origin, watchedAt, item)) {
            return;
        }
        WatchStatus next = finishedMainRun(userId, title.getId()) ? WatchStatus.COMPLETED : WatchStatus.WATCHING;
        // Only on a change: a rewatch of a finished series must not move the
        // day it was finished, which is what tells its new episodes apart.
        if (item.getId() == null || item.getStatus() != next) {
            item.transitionTo(next);
            items.save(item);
        } else if (item.getStartedAt() == null) {
            // An entry made straight as Watching (a sync, "still watching")
            // starts with its first episode.
            item.setStartedAt(Instant.now());
            items.save(item);
        }
    }

    private static boolean setAside(WatchlistItem item) {
        return item.getStatus() == WatchStatus.ON_HOLD || item.getStatus() == WatchStatus.DROPPED;
    }

    /**
     * Whether a viewing is a reason to take a title off hold, or to start one
     * again that was dropped (#479).
     *
     * <p>What the person does by hand always is. A viewing a linked service
     * reports is one when it happened after that: they are watching it again.
     * One from before is history the person knew about, such as a first sync
     * filling in the episodes watched before the series was dropped. A file is
     * history, all of it.
     *
     * <p>When the title was set aside is not kept; the entry's last change
     * stands in for it. A rating or a note added later moves that on, which at worst
     * leaves a title where the person put it.
     */
    private static boolean outweighsSettingAside(WatchOrigin origin, Instant watchedAt, WatchlistItem item) {
        return switch (origin) {
            case MANUAL -> true;
            case FILE_IMPORT -> false;
            default -> watchedAt.isAfter(item.getUpdatedAt());
        };
    }

    /**
     * Takes the entry's row lock and reads the entry again under it, so that
     * whatever decides on the entry next does so one at a time (#495).
     *
     * <p>Marks of one title arriving together (two devices, a tap beside a
     * sync) each count the watched episodes without the others' until those
     * commit. Unlocked, the two that finish a series both saw one episode
     * missing, and it stayed Watching with everything watched; and two that
     * both changed the entry (its first episode, its last, a film) met on
     * its version, so one of them failed. Locked, the later one reads and
     * counts after the earlier one has committed. That relies on Read
     * Committed, where a statement sees what was committed while the one
     * before it waited.
     *
     * <p>Marks, unmarks, syncs and imports already wait for each other in
     * {@link WatchlistItemRepository#lockPlace}; this lock is against what
     * changes an entry without it, such as setting its status.
     *
     * <p>Per entry and not per person, so a long sync holds up marks of the
     * title it is writing only. The order of locks: the entry's lock is the
     * last one a transaction takes, after {@code lockPlace} and never before.
     *
     * <p>A new entry needs none: nobody else can see it before this
     * transaction commits, and whoever would make one waits in
     * {@code lockPlace}.
     *
     * @return false if the entry was removed while this waited. It is then
     *         as if it had never been in the library.
     */
    private boolean inTurn(WatchlistItem item) {
        return item.getId() == null || items.lockAndRefresh(item);
    }

    /**
     * The person's own entry, for a change to it that a mark or a sync may
     * meet: read before that one committed, the change failed on the entry's
     * version and was lost (#500).
     */
    private WatchlistItem requireItemInTurn(Long userId, Long itemId) {
        WatchlistItem item = requireItem(userId, itemId);
        if (!inTurn(item)) {
            throw NotFoundException.of("Watchlist item", itemId);
        }
        return item;
    }

    /** Aired and watched episodes of a series' main run; zeroes when nothing has aired. */
    private SeriesProgressCounts mainRun(Long userId, Long titleId) {
        return episodes.progressForTitles(userId, List.of(titleId)).stream()
                .findFirst()
                .orElseGet(() -> new SeriesProgressCounts(titleId, 0, 0));
    }

    /** Whether every aired episode of the main run is watched, and there is at least one. */
    private boolean finishedMainRun(Long userId, Long titleId) {
        SeriesProgressCounts run = mainRun(userId, titleId);
        return run.airedEpisodes() > 0 && run.watchedEpisodes() >= run.airedEpisodes();
    }

    /**
     * Whether the episode first aired after the series was set to Watched.
     * An entry added straight as Watched (a taste swipe, "add as Watched")
     * has no finished date; when it was added stands in for it.
     */
    private static boolean airedAfterFinishing(Episode episode, WatchlistItem item) {
        Instant finished = item.getCompletedAt() != null ? item.getCompletedAt() : item.getAddedAt();
        return episode != null && episode.getAirDate() != null && finished != null
                && episode.getAirDate().isAfter(finished.atZone(ZoneOffset.UTC).toLocalDate());
    }

    /**
     * Marks every aired episode up to and including the given one as watched.
     *
     * <p>The single most-used action in a tracker: someone who finished a
     * series years ago should be able to record all of it in one gesture, and
     * someone who missed logging three episodes should not have to tap three
     * times.
     *
     * <p>Idempotent by design. Episodes already watched are left completely
     * alone rather than bumped -- marking up to S03E04 twice must not turn the
     * first three seasons into rewatches, which is exactly what calling
     * {@link #logEpisodeWatched} in a loop would do. The count of what was
     * skipped is returned so a client can say something honest.
     *
     * <p>Season 0 specials are excluded: "everything up to here" means the main
     * run, and sweeping specials in would mark episodes the user may never have
     * watched.
     */
    @Transactional
    public BulkMarkResult markWatchedUpTo(Long userId, Long episodeId, Instant watchedAt) {
        AppUser user = requireUser(userId);
        Episode target = episodes.findById(episodeId)
                .orElseThrow(() -> NotFoundException.of("Episode", episodeId));
        Title title = target.getTitle();
        Instant when = watchedAt == null ? Instant.now() : watchedAt;

        List<Episode> upTo = episodes.findAiredUpTo(
                title.getId(), target.getSeasonNumber(), target.getEpisodeNumber());
        return markAll(user, title, upTo, when);
    }

    /**
     * Marks every aired episode of one season watched, and nothing else.
     *
     * <p>Idempotent in the same way as {@link #markWatchedUpTo}: episodes
     * already watched are left alone rather than turned into rewatches, so a
     * season half-watched is completed, not restarted. Earlier seasons are not
     * touched; that is what "mark all up to here" is for.
     *
     * <p>As with up-to, a series not in the library yet is added to it by
     * the mark (#407). A season with nothing aired, or one that does not
     * exist, marks nothing and says so in the counts.
     */
    @Transactional
    public BulkMarkResult markSeasonWatched(Long userId, Long titleId, int seasonNumber, Instant watchedAt) {
        AppUser user = requireUser(userId);
        Title title = titles.findById(titleId)
                .filter(t -> t.getTitleType() == TitleType.TV_SERIES)
                .orElseThrow(() -> NotFoundException.of("Series", titleId));
        Instant when = watchedAt == null ? Instant.now() : watchedAt;
        return markAll(user, title, episodes.findAiredInSeason(titleId, seasonNumber), when);
    }

    /**
     * Ticks every aired episode of a series' main run, without a date, and
     * leaves the library entry, if there is one, at Completed.
     *
     * <p>What "Watched" means for a series (#168): setting the status ticks
     * the episodes too, so progress, Up Next and the episode list agree with
     * it. The ticks carry no date and write no {@code watch_event}: the
     * person said they have seen it, not when, so history, stats, the streak
     * and the Friends feed are left as they were (user's decision,
     * 2026-12-09). Episodes already watched keep their dates; specials are
     * left alone, as with up-to. Not used by the taste deck.
     */
    @Transactional
    public BulkMarkResult markSeriesWatched(Long userId, Long titleId) {
        AppUser user = requireUser(userId);
        Title title = titles.findById(titleId)
                .filter(t -> t.getTitleType() == TitleType.TV_SERIES)
                .orElseThrow(() -> NotFoundException.of("Series", titleId));
        items.lockPlace(userId, titleId);
        Set<Long> alreadyWatched = episodeWatches.findWatchedEpisodeIdSet(userId, titleId);
        int newlyMarked = 0;
        int skipped = 0;
        for (Episode episode : episodes.findAiredByTitleId(titleId)) {
            if (episode.getSeasonNumber() == null || episode.getSeasonNumber() <= 0) continue;
            if (alreadyWatched.contains(episode.getId())) {
                skipped++;
                continue;
            }
            episodeWatches.save(new EpisodeWatch(user, episode, null));
            newlyMarked++;
        }
        SeriesProgressCounts run = mainRun(userId, titleId);
        BulkMarkResult result = new BulkMarkResult(titleId, newlyMarked, skipped,
                (int) run.watchedEpisodes(), (int) run.airedEpisodes());
        // The person said Watched, so that is what it ends as, specials or not.
        items.findByUserIdAndTitleId(userId, titleId).filter(this::inTurn).ifPresent(item -> {
            if (item.getStatus() != WatchStatus.COMPLETED) {
                item.transitionTo(WatchStatus.COMPLETED);
                items.save(item);
            }
        });
        return result;
    }

    /**
     * Sets an entry to Watched (Completed) and, for a series, ticks its aired
     * episodes too (#168), all in one transaction. A film only changes status.
     */
    @Transactional
    public WatchlistItem markWatched(Long userId, Long itemId) {
        WatchlistItem item = requireItem(userId, itemId);
        // In turn with a sync of the same series (#499), and then on the
        // entry as it is: it was read before the wait.
        items.lockPlace(userId, item.getTitle().getId());
        if (!inTurn(item)) {
            throw NotFoundException.of("Watchlist item", itemId);
        }
        item.transitionTo(WatchStatus.COMPLETED);
        items.save(item);
        if (item.getTitle().getTitleType() == TitleType.TV_SERIES) {
            markSeriesWatched(userId, item.getTitle().getId());
        }
        return requireItem(userId, itemId);
    }

    private BulkMarkResult markAll(AppUser user, Title title, List<Episode> upTo, Instant when) {
        Long userId = user.getId();
        items.lockPlace(userId, title.getId());
        // One query for what is already watched, rather than a lookup per
        // episode: this runs over a whole series.
        Set<Long> alreadyWatched = episodeWatches.findWatchedEpisodeIdSet(userId, title.getId());

        int newlyMarked = 0;
        int skipped = 0;
        for (Episode episode : upTo) {
            if (alreadyWatched.contains(episode.getId())) {
                skipped++;
                continue;
            }
            episodeWatches.save(new EpisodeWatch(user, episode, when));

            // Still one watch event per episode: the history is the record of
            // what happened, and collapsing a catch-up into a single event
            // would lose which episodes it covered.
            WatchEvent event = WatchEvent.forEpisode(user, episode, when);
            watchEvents.save(event);
            newlyMarked++;
        }

        // A mark that had nothing to mark (up to a special, a season with
        // nothing aired) says nothing about the series: it neither adds it
        // to the library nor starts it.
        if (!upTo.isEmpty()) {
            advanceSeriesStatus(userId, title, WatchOrigin.MANUAL, null, when);
        }

        SeriesProgressCounts run = mainRun(userId, title.getId());
        return new BulkMarkResult(title.getId(), newlyMarked, skipped,
                (int) run.watchedEpisodes(), (int) run.airedEpisodes());
    }

    /**
     * What a bulk mark changed.
     *
     * @param watchedEpisodes how much of the main run is watched now
     * @param airedEpisodes   how much of the main run has aired; specials are
     *                        in neither count, as everywhere progress is shown
     */
    public record BulkMarkResult(
            Long titleId, int newlyMarked, int alreadyWatched, int watchedEpisodes, int airedEpisodes) {
    }

    /**
     * Removes an episode from the user's watched history entirely.
     *
     * <p>People mark the wrong episode constantly -- one row down in a list of
     * near-identical titles -- so this is a routine correction rather than an
     * edge case.
     *
     * <p>Deletes the history events as well as the current-state row. The
     * append-only {@code watch_event} log is what {@code episode_watch} and
     * {@code watchlist_item} are derived from; keeping events for an episode the
     * user says they never watched would mean any recomputation silently
     * restored it.
     *
     * @return whether anything was actually watched to begin with
     */
    @Transactional
    public boolean unmarkEpisode(Long userId, Long episodeId) {
        return unmarkEpisode(userId, episodeId, false);
    }

    /**
     * As above.
     *
     * @param undo whether this takes back a mark made by mistake. That says
     *             nothing about whether the person has seen the episode, so what
     *             a sync or a file knows of it still counts: "mark all up to
     *             here" and Undo used to keep a whole series' history out for
     *             good (#479). What was unwatched before stays unwatched.
     */
    @Transactional
    public boolean unmarkEpisode(Long userId, Long episodeId, boolean undo) {
        requireUser(userId);
        Episode episode = episodes.findById(episodeId)
                .orElseThrow(() -> NotFoundException.of("Episode", episodeId));

        items.lockPlace(userId, episode.getTitle().getId());
        EpisodeWatch watch = episodeWatches.findByUserIdAndEpisodeId(userId, episodeId).orElse(null);
        List<WatchEvent> events = watchEvents.findByUserIdAndEpisodeId(userId, episodeId);

        if (watch == null && events.isEmpty()) {
            // Idempotent: unmarking something already unwatched is a no-op, not
            // an error. A client retrying after a dropped response must not see
            // a failure for work that is already done.
            return false;
        }

        if (watch != null) {
            episodeWatches.delete(watch);
        }
        watchEvents.deleteAll(events);
        if (!undo) {
            // So no sync, not even a Full sync of the Plex history, ticks it again (#187).
            unwatched.mark(userId, episode.getTitle().getId(), episodeId, Instant.now());
        }

        recomputeStatus(userId, episode.getTitle());
        return true;
    }

    /**
     * Deletes one history entry, leaving the rest of the episode's history
     * intact.
     *
     * <p>Distinct from {@link #unmarkEpisode}: removing one of three rewatches
     * should leave the episode watched, with a lower watch count. Only when the
     * last event for an episode goes does the episode stop being watched.
     */
    @Transactional
    public void deleteWatchEvent(Long userId, Long eventId) {
        deleteWatchEvent(userId, eventId, false);
    }

    /**
     * As above.
     *
     * @param undo whether this takes back a mark made by mistake, see
     *             {@link #unmarkEpisode(Long, Long, boolean)}
     */
    @Transactional
    public void deleteWatchEvent(Long userId, Long eventId, boolean undo) {
        WatchEvent event = watchEvents.findById(eventId)
                .orElseThrow(() -> NotFoundException.of("Watch event", eventId));

        // 404 rather than 403 for somebody else's event: a 403 would confirm it
        // exists, and event ids are sequential.
        if (!event.getUser().getId().equals(userId)) {
            throw NotFoundException.of("Watch event", eventId);
        }

        Episode episode = event.getEpisode();
        Title title = event.getTitle();
        items.lockPlace(userId, title.getId());
        watchEvents.delete(event);
        if (!undo) {
            // So no sync brings this viewing back (#187). Marks the whole episode
            // or film: older viewings of it a sync has not brought yet stay out too.
            unwatched.mark(userId, title.getId(), episode == null ? null : episode.getId(), Instant.now());
        }

        List<WatchEvent> remaining = episode != null
                ? watchEvents.findByUserIdAndEpisodeId(userId, episode.getId())
                : watchEvents.findByUserIdAndTitleIdOrderByWatchedAtDesc(userId, title.getId()).stream()
                        .filter(other -> other.getEpisode() == null)
                        .toList();
        // The oldest viewing left is the first one again, even if it was
        // filed as a rewatch of the one just deleted.
        List<WatchEvent> oldestFirst = remaining.stream()
                .sorted(Comparator.comparing(WatchEvent::getWatchedAt).thenComparing(WatchEvent::getId))
                .toList();
        for (int i = 0; i < oldestFirst.size(); i++) {
            WatchEvent other = oldestFirst.get(i);
            if (other.isRewatch() != (i > 0)) {
                other.setRewatch(i > 0);
                watchEvents.save(other);
            }
        }

        if (episode != null) {
            episodeWatches.findByUserIdAndEpisodeId(userId, episode.getId()).ifPresent(watch -> {
                if (remaining.isEmpty()) {
                    episodeWatches.delete(watch);
                } else {
                    // The count follows the history rather than being
                    // decremented blindly, so the two cannot drift.
                    watch.setWatchCount(remaining.size());
                    watch.setWatchedAt(remaining.stream()
                            .map(WatchEvent::getWatchedAt)
                            .max(Comparator.naturalOrder())
                            .orElse(watch.getWatchedAt()));
                    episodeWatches.save(watch);
                }
            });
        }

        recomputeStatus(userId, title);
    }

    /**
     * Recomputes a title's status after history was removed.
     *
     * <p>Unlike {@link #advanceSeriesStatus} this moves in both directions: a
     * series can fall out of COMPLETED, and back to WATCHLIST when nothing is
     * watched any more.
     *
     * <p>A film goes by its own history, not by episodes it does not have: it
     * stays Watched while any viewing of it is left, so deleting one of two
     * entries (the routine correction of a duplicate) no longer sends a
     * watched film back to the Watchlist (#411). For a film this only ever
     * goes down: one somebody put back on the Watchlist by hand is not made
     * Watched again by deleting a viewing.
     *
     * <p>ON_HOLD and DROPPED are left alone. Those are statements the user made
     * about their intent, and unmarking an episode is not a reason to overrule
     * them. A status that does not change is not written again, so the day a
     * title was finished survives a deleted rewatch.
     */
    private void recomputeStatus(Long userId, Title title) {
        // In turn with the marks: an unmark beside a mark counts too.
        items.findByUserIdAndTitleId(userId, title.getId()).filter(this::inTurn).ifPresent(item -> {
            if (item.getStatus() == WatchStatus.ON_HOLD || item.getStatus() == WatchStatus.DROPPED) {
                return;
            }

            WatchStatus next;
            if (title.getTitleType() != TitleType.TV_SERIES) {
                boolean viewingLeft = watchEvents.existsByUserIdAndTitleIdAndEpisodeIsNull(userId, title.getId());
                next = viewingLeft ? item.getStatus() : WatchStatus.WATCHLIST;
            } else if (episodeWatches.countByUserIdAndTitleId(userId, title.getId()) == 0) {
                // Nothing at all, specials included.
                next = WatchStatus.WATCHLIST;
            } else {
                next = finishedMainRun(userId, title.getId()) ? WatchStatus.COMPLETED : WatchStatus.WATCHING;
            }
            if (item.getStatus() != next) {
                item.transitionTo(next);
                items.save(item);
            }
        });
    }

    /** Progress through the aired episodes of a series, plus what to watch next. */
    @Transactional(readOnly = true)
    public TitleProgress progress(Long userId, Long titleId) {
        Title title = titles.findById(titleId)
                .orElseThrow(() -> NotFoundException.of("Title", titleId));

        // Season 0 is TMDB's specials bucket; counting it would distort progress.
        List<Episode> aired = episodes.findAiredByTitleId(titleId).stream()
                .filter(e -> e.getSeasonNumber() != null && e.getSeasonNumber() > 0)
                .toList();

        Set<Long> watched = new HashSet<>(episodeWatches.findWatchedEpisodeIds(userId, titleId));

        Episode next = NextEpisode.of(aired, episodeWatches.findByUserIdAndTitleId(userId, titleId));

        int watchedCount = (int) aired.stream().filter(e -> watched.contains(e.getId())).count();
        int remainingMinutes = aired.stream()
                .filter(e -> !watched.contains(e.getId()))
                .mapToInt(e -> e.getRuntimeMinutes() != null
                        ? e.getRuntimeMinutes()
                        : (title.getRuntimeMinutes() != null ? title.getRuntimeMinutes() : 0))
                .sum();
        int percent = aired.isEmpty() ? 0 : (int) Math.round(watchedCount * 100.0 / aired.size());

        return new TitleProgress(
                title.getId(),
                text.titleName(title),
                aired.size(),
                watchedCount,
                percent,
                next == null ? null : next.getId(),
                next == null ? null : next.code(),
                next == null ? null : text.episodeName(next),
                remainingMinutes);
    }

    private StreamingService resolveService(Long serviceId) {
        return serviceId == null ? null : services.findById(serviceId)
                .orElseThrow(() -> NotFoundException.of("Streaming service", serviceId));
    }

    private AppUser requireUser(Long userId) {
        return users.findById(userId).orElseThrow(() -> NotFoundException.of("User", userId));
    }

    /** Loads an item and enforces that it belongs to the calling user. */
    private WatchlistItem requireItem(Long userId, Long itemId) {
        WatchlistItem item = items.findById(itemId)
                .orElseThrow(() -> NotFoundException.of("Watchlist item", itemId));
        if (!item.getUser().getId().equals(userId)) {
            throw NotFoundException.of("Watchlist item", itemId);
        }
        return item;
    }
}
