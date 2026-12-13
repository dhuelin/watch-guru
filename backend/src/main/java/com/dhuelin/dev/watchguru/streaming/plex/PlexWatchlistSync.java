package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.PlexDiscoverMiss;
import com.dhuelin.dev.watchguru.streaming.domain.PlexDiscoverTitle;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.PlexDiscoverMissRepository;
import com.dhuelin.dev.watchguru.streaming.repository.PlexDiscoverTitleRepository;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistKey;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistSyncEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Keeps the Watchlist here and the Plex account's Watchlist in step, both
 * ways (#307): Plex's side of {@link WatchlistSyncEngine}, which decides and
 * records what changes.
 *
 * <p>Plex names titles by its own id, so each one is looked up once
 * ({@link PlexDiscoverClient#metadata}) and the answer kept for everybody in
 * {@code plex_discover_title}. Adding a title Plex has not been seen with
 * means searching Plex by name and taking the result whose metadata carries
 * the same TMDB id; nothing is ever added by name alone.
 */
@Service
public class PlexWatchlistSync {

    private static final Logger log = LoggerFactory.getLogger(PlexWatchlistSync.class);

    static final String ORIGIN_REF = "plex:watchlist";

    /** Titles one run may search Plex for; the rest are added by later runs. */
    static final int SEARCHES_PER_RUN = 25;

    /** Search results looked at for one title, best first. */
    static final int CANDIDATES = 5;

    /** How long "Plex knows no TMDB id for this" is believed before asking again. */
    static final Duration RECHECK_UNKNOWN = Duration.ofDays(30);

    /** How long "a search on Plex found no match" is believed before searching again. */
    static final Duration RECHECK_MISS = Duration.ofDays(14);

    private final WatchlistSyncEngine engine;
    private final PlexDiscoverClient discover;
    private final PlexDiscoverTitleRepository known;
    private final PlexDiscoverMissRepository misses;
    private final TitleRepository titles;
    private final Clock clock;

    /** Between calls to Plex Discover, which publishes no limit: a few a second. */
    private Duration callInterval = Duration.ofMillis(200);

    public PlexWatchlistSync(WatchlistSyncEngine engine,
                             PlexDiscoverClient discover,
                             PlexDiscoverTitleRepository known,
                             PlexDiscoverMissRepository misses,
                             TitleRepository titles,
                             Clock clock) {
        this.engine = engine;
        this.discover = discover;
        this.known = known;
        this.misses = misses;
        this.titles = titles;
        this.clock = clock;
    }

    void setCallIntervalForTests(Duration interval) {
        this.callInterval = interval;
    }

    /** The switch and last result for a link; a default (off) one when never set. */
    public WatchlistSync stateOf(LinkedStreamingAccount account) {
        return engine.stateOf(account);
    }

    /** Turns the switch on or off; see {@link WatchlistSyncEngine#setEnabled}. */
    public WatchlistSync setEnabled(LinkedStreamingAccount account, boolean enabled) {
        return engine.setEnabled(account, enabled);
    }

    /** Whether the switch is on, without making a row. */
    public boolean isEnabled(LinkedStreamingAccount account) {
        return engine.isEnabled(account);
    }

    /**
     * One sync, if the switch is on. Never throws. Called only from
     * {@link PlexSyncService}, which runs one sync per link at a time.
     *
     * @param token the account's plex.tv token
     */
    public void sync(LinkedStreamingAccount account, String token) {
        engine.sync(account, new Side(token));
    }

    /** Puts FAILED on the screen, if the switch is on, for a run that never got this far. */
    public void noteFailure(LinkedStreamingAccount account) {
        engine.noteFailure(account);
    }

    /** Plex, for one run. */
    private final class Side implements WatchlistSyncEngine.Provider {

        private final String token;
        /**
         * The Plex ids of each title read from the Watchlist, for removing it:
         * more than one when Plex lists the same film twice.
         */
        private final Map<WatchlistKey, List<String>> ratingKeys = new HashMap<>();
        private long lastCall;

        Side(String token) {
            this.token = token;
        }

        @Override
        public String name() {
            return "Plex";
        }

        @Override
        public String originRef() {
            return ORIGIN_REF;
        }

        @Override
        public WatchlistSyncEngine.Read read() {
            pace();
            List<PlexDiscoverClient.Item> items = discover.watchlist(token);
            Map<String, PlexDiscoverTitle> cached = known.findAllById(items.stream()
                            .map(PlexDiscoverClient.Item::ratingKey)
                            .filter(PlexDiscoverClient::isRatingKey)
                            .toList())
                    .stream()
                    .collect(Collectors.toMap(PlexDiscoverTitle::getRatingKey, Function.identity()));

            Map<WatchlistKey, Instant> there = new HashMap<>();
            int unmatched = 0;
            for (PlexDiscoverClient.Item item : items) {
                TitleType type = typeOf(item.type());
                if (type == null) {
                    // Not a film or series (a collection, say): nothing here to match.
                    continue;
                }
                if (!PlexDiscoverClient.isRatingKey(item.ratingKey())) {
                    unmatched++;
                    continue;
                }
                Optional<Long> tmdb = tmdbOf(item.ratingKey(), type, cached.get(item.ratingKey()));
                if (tmdb.isEmpty()) {
                    unmatched++;
                    continue;
                }
                WatchlistKey key = new WatchlistKey(type, tmdb.get());
                there.put(key, null);
                ratingKeys.computeIfAbsent(key, k -> new ArrayList<>()).add(item.ratingKey());
            }
            return new WatchlistSyncEngine.Read(there, unmatched);
        }

        @Override
        public WatchlistSyncEngine.Change remove(Set<WatchlistKey> keys, WatchlistSyncEngine.StillOn stillOn) {
            Set<WatchlistKey> done = new HashSet<>();
            for (WatchlistKey key : keys) {
                List<String> ids = ratingKeys.getOrDefault(key, List.of());
                if (ids.isEmpty()) {
                    continue;
                }
                stillOn.check();
                try {
                    for (String ratingKey : ids) {
                        pace();
                        discover.remove(token, ratingKey);
                    }
                    done.add(key);
                } catch (PlexException e) {
                    if (!refusedThisTitle(e)) {
                        // What was taken off before still counts.
                        log.warn("Plex stopped taking titles off the Watchlist: {}", e.toString());
                        return new WatchlistSyncEngine.Change(done, false, 0, true);
                    }
                    log.debug("Plex would not take {} off the Watchlist: {}", key, e.toString());
                }
            }
            return new WatchlistSyncEngine.Change(done, false, 0);
        }

        @Override
        public WatchlistSyncEngine.Change add(Set<WatchlistKey> keys, WatchlistSyncEngine.StillOn stillOn) {
            Set<WatchlistKey> done = new HashSet<>();
            int notFound = 0;
            int searches = 0;
            Instant missesSince = clock.instant().minus(RECHECK_MISS);
            for (WatchlistKey key : keys) {
                Optional<String> ratingKey = knownRatingKey(key);
                if (ratingKey.isEmpty()) {
                    boolean missedLately = misses.findById(key.encode())
                            .filter(miss -> miss.getCheckedAt().isAfter(missesSince))
                            .isPresent();
                    if (missedLately) {
                        // Not on Plex when last searched: not searched again yet.
                        notFound++;
                        continue;
                    }
                    if (searches >= SEARCHES_PER_RUN) {
                        // Neither done nor missing: a later run adds it.
                        continue;
                    }
                    searches++;
                    try {
                        ratingKey = find(key);
                    } catch (PlexException e) {
                        // Plex stopped answering: what was added before still counts.
                        log.warn("Plex stopped answering a search: {}", e.toString());
                        return new WatchlistSyncEngine.Change(done, false, notFound, true);
                    }
                    if (ratingKey.isEmpty()) {
                        rememberMiss(key);
                    }
                }
                if (ratingKey.isEmpty()) {
                    notFound++;
                    continue;
                }
                stillOn.check();
                pace();
                try {
                    discover.add(token, ratingKey.get());
                    done.add(key);
                } catch (PlexException e) {
                    if (!refusedThisTitle(e)) {
                        // What was added before still counts.
                        log.warn("Plex stopped adding titles to the Watchlist: {}", e.toString());
                        return new WatchlistSyncEngine.Change(done, false, notFound, true);
                    }
                    notFound++;
                    if (e.getCause() instanceof org.springframework.web.client.HttpClientErrorException.NotFound) {
                        // An id Plex no longer has: forgotten, so a later run searches again.
                        known.deleteById(ratingKey.get());
                    }
                    log.debug("Plex would not add {} to the Watchlist: {}", key, e.toString());
                }
            }
            return new WatchlistSyncEngine.Change(done, false, notFound);
        }

        /** The TMDB id of a Watchlist entry, from what is kept or by asking Plex once. */
        private Optional<Long> tmdbOf(String ratingKey, TitleType type, PlexDiscoverTitle cached) {
            if (cached != null && (cached.getTmdbId() != null
                    || cached.getCheckedAt().isAfter(clock.instant().minus(RECHECK_UNKNOWN)))) {
                return Optional.ofNullable(cached.getTmdbId());
            }
            PlexDiscoverClient.Item item = metadata(ratingKey).orElse(null);
            if (item == null) {
                // Gone from Plex while still on the list: nothing to match it
                // to, and not asked about again for a while.
                remember(ratingKey, type, null);
                return Optional.empty();
            }
            Long tmdb = item.tmdbId().orElse(null);
            remember(ratingKey, type, tmdb);
            return Optional.ofNullable(tmdb);
        }

        private Optional<String> knownRatingKey(WatchlistKey key) {
            List<String> read = ratingKeys.get(key);
            if (read != null && !read.isEmpty()) {
                return Optional.of(read.getFirst());
            }
            return known.findByTitleTypeAndTmdbId(key.type(), key.tmdbId()).stream()
                    .map(PlexDiscoverTitle::getRatingKey)
                    .filter(PlexDiscoverClient::isRatingKey)
                    .findFirst();
        }

        /**
         * Searches Plex by name, then takes the first result (same year
         * first) whose metadata names the same TMDB title.
         */
        private Optional<String> find(WatchlistKey key) {
            Title title = titles.findByTmdbIdAndTitleType(key.tmdbId(), key.type()).orElse(null);
            if (title == null || title.getPrimaryTitle() == null || title.getPrimaryTitle().isBlank()) {
                return Optional.empty();
            }
            Integer year = yearOf(title);
            pace();
            List<PlexDiscoverClient.Item> results = new ArrayList<>(
                    discover.search(token, title.getPrimaryTitle(), key.type() == TitleType.MOVIE));
            // Stable: Plex's own order within each group.
            results.sort(Comparator.comparing(item -> year == null || !year.equals(item.year())));
            int looked = 0;
            for (PlexDiscoverClient.Item candidate : results) {
                if (looked >= CANDIDATES) {
                    break;
                }
                if (!PlexDiscoverClient.isRatingKey(candidate.ratingKey())) {
                    continue;
                }
                looked++;
                Optional<PlexDiscoverTitle> cached = known.findById(candidate.ratingKey());
                Long tmdb;
                if (cached.isPresent() && (cached.get().getTmdbId() != null
                        || cached.get().getCheckedAt().isAfter(clock.instant().minus(RECHECK_UNKNOWN)))) {
                    tmdb = cached.get().getTmdbId();
                } else {
                    tmdb = candidate.tmdbId().orElseGet(() ->
                            metadata(candidate.ratingKey()).flatMap(PlexDiscoverClient.Item::tmdbId).orElse(null));
                    remember(candidate.ratingKey(), key.type(), tmdb);
                }
                if (Objects.equals(tmdb, key.tmdbId())) {
                    return Optional.of(candidate.ratingKey());
                }
            }
            log.debug("Plex has no match for {} ({})", key, title.getPrimaryTitle());
            return Optional.empty();
        }

        private Optional<PlexDiscoverClient.Item> metadata(String ratingKey) {
            pace();
            return discover.metadata(token, ratingKey);
        }

        private void remember(String ratingKey, TitleType type, Long tmdbId) {
            try {
                known.save(new PlexDiscoverTitle(ratingKey, type, tmdbId, clock.instant()));
            } catch (RuntimeException e) {
                // Kept by another run at the same moment, or not at all: either
                // way the next run can ask again.
                log.debug("Could not keep Plex id {}: {}", ratingKey, e.toString());
            }
        }

        private void rememberMiss(WatchlistKey key) {
            try {
                misses.save(new PlexDiscoverMiss(key.encode(), clock.instant()));
            } catch (RuntimeException e) {
                log.debug("Could not keep the Plex miss for {}: {}", key, e.toString());
            }
        }

        private void pace() {
            long wait = callInterval.toNanos() - (System.nanoTime() - lastCall);
            if (lastCall != 0 && wait > 0) {
                try {
                    Thread.sleep(Duration.ofNanos(wait));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            lastCall = System.nanoTime();
        }
    }

    /**
     * Plex turned down this one title (a 4xx other than a sign-in or rate
     * problem): skip it and carry on. Anything else stops the writing.
     */
    static boolean refusedThisTitle(PlexException e) {
        if (e.isAuthFailure() || !(e.getCause() instanceof org.springframework.web.client.HttpClientErrorException http)) {
            return false;
        }
        int code = http.getStatusCode().value();
        return code != 401 && code != 403 && code != 429;
    }

    static TitleType typeOf(String plexType) {
        if ("movie".equals(plexType)) {
            return TitleType.MOVIE;
        }
        if ("show".equals(plexType)) {
            return TitleType.TV_SERIES;
        }
        return null;
    }

    private static Integer yearOf(Title title) {
        LocalDate date = title.getTitleType() == TitleType.MOVIE ? title.getReleaseDate() : title.getFirstAirDate();
        return date == null ? null : date.getYear();
    }
}
