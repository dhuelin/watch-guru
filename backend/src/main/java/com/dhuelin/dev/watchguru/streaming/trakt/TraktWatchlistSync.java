package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistKey;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistSyncEngine;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the Watchlist here and the Trakt watchlist in step, both ways (#305):
 * Trakt's side of {@link WatchlistSyncEngine}, which decides and records what
 * changes.
 */
@Service
public class TraktWatchlistSync {

    /** Titles per call to Trakt, well inside what one request may carry. */
    private static final int BATCH = 100;

    static final String ORIGIN_REF = "trakt:watchlist";

    private final WatchlistSyncEngine engine;
    private final TraktClient trakt;

    /**
     * When each link last wrote to Trakt, so one run's first write is paced
     * against the previous run's last; see {@link Pacer}.
     */
    private final Map<Long, Long> lastWrite = new ConcurrentHashMap<>();

    /** One write a second, Trakt's limit; shorter in tests. */
    private Duration writeInterval = Duration.ofMillis(1100);

    public TraktWatchlistSync(WatchlistSyncEngine engine, TraktClient trakt) {
        this.engine = engine;
        this.trakt = trakt;
    }

    void setWriteIntervalForTests(Duration interval) {
        this.writeInterval = interval;
    }

    /** The switch and last result for a link; a default (off) one when never set. */
    public WatchlistSync stateOf(LinkedStreamingAccount account) {
        return engine.stateOf(account);
    }

    /** Turns the switch on or off; see {@link WatchlistSyncEngine#setEnabled}. */
    public WatchlistSync setEnabled(LinkedStreamingAccount account, boolean enabled) {
        return engine.setEnabled(account, enabled);
    }

    /**
     * One sync, if the switch is on. Never throws. Called only from
     * {@link TraktSyncService#sync}, which runs one sync per link at a time.
     */
    public void sync(LinkedStreamingAccount account, String accessToken) {
        engine.sync(account, new Side(accessToken, new Pacer(writeInterval, lastWrite, account.getId())));
    }

    /** Puts FAILED on the screen, if the switch is on, for a run that never got this far. */
    public void noteFailure(LinkedStreamingAccount account) {
        engine.noteFailure(account);
    }

    /** Trakt, for one run. */
    private final class Side implements WatchlistSyncEngine.Provider {

        private final String token;
        private final Pacer pacer;

        Side(String token, Pacer pacer) {
            this.token = token;
            this.pacer = pacer;
        }

        @Override
        public String name() {
            return "Trakt";
        }

        @Override
        public String originRef() {
            return ORIGIN_REF;
        }

        @Override
        public WatchlistSyncEngine.Read read() {
            Map<WatchlistKey, Instant> there = new HashMap<>();
            int unmatched = 0;
            for (TraktResponses.WatchlistEntry entry : trakt.watchlist(token)) {
                Optional<WatchlistKey> key = keyOf(entry);
                if (key.isPresent()) {
                    there.put(key.get(), entry.listedAt());
                } else if ("movie".equals(entry.type()) || "show".equals(entry.type())) {
                    unmatched++;
                }
            }
            return new WatchlistSyncEngine.Read(there, unmatched);
        }

        @Override
        public WatchlistSyncEngine.Change remove(Set<WatchlistKey> keys, WatchlistSyncEngine.StillOn stillOn) {
            return change(keys, false, stillOn);
        }

        @Override
        public WatchlistSyncEngine.Change add(Set<WatchlistKey> keys, WatchlistSyncEngine.StillOn stillOn) {
            return change(keys, true, stillOn);
        }

        private WatchlistSyncEngine.Change change(Set<WatchlistKey> keys, boolean add,
                                                  WatchlistSyncEngine.StillOn stillOn) {
            Set<WatchlistKey> done = new HashSet<>();
            int notFound = 0;
            List<WatchlistKey> all = new ArrayList<>(keys);
            for (int from = 0; from < all.size(); from += BATCH) {
                List<WatchlistKey> batch = all.subList(from, Math.min(from + BATCH, all.size()));
                List<TraktResponses.IdsOnly> movies = new ArrayList<>();
                List<TraktResponses.IdsOnly> shows = new ArrayList<>();
                for (WatchlistKey key : batch) {
                    TraktResponses.IdsOnly ids = new TraktResponses.IdsOnly(new TraktResponses.TmdbId(key.tmdbId()));
                    (key.type() == TitleType.MOVIE ? movies : shows).add(ids);
                }
                TraktResponses.WatchlistChange change = new TraktResponses.WatchlistChange(movies, shows);
                // Turned off or disconnected meanwhile: write nothing more to Trakt.
                stillOn.check();
                pacer.pace();
                TraktResponses.WatchlistChangeResult result;
                try {
                    result = add
                            ? trakt.addToWatchlist(token, change)
                            : trakt.removeFromWatchlist(token, change);
                } catch (TraktException e) {
                    if (add && e.isLimitReached()) {
                        return new WatchlistSyncEngine.Change(done, true, notFound);
                    }
                    if (done.isEmpty() && notFound == 0) {
                        throw e;
                    }
                    // Earlier batches went through: they are recorded, so the
                    // next run neither repeats nor undoes them.
                    return new WatchlistSyncEngine.Change(done, false, notFound, true);
                } finally {
                    pacer.wrote();
                }

                Set<WatchlistKey> missing = notFound(result);
                for (WatchlistKey key : batch) {
                    if (missing.contains(key)) {
                        notFound++;
                    } else {
                        done.add(key);
                    }
                }
            }
            return new WatchlistSyncEngine.Change(done, false, notFound);
        }
    }

    /**
     * Trakt allows one authenticated write a second per user. One per run:
     * waits out the rest of that second since the run's last write, so a run
     * that both removes and adds, or writes several batches, is not answered
     * with 429.
     */
    private static final class Pacer {

        private final Duration interval;
        private final Map<Long, Long> lastWrites;
        private final Long linkId;

        Pacer(Duration interval, Map<Long, Long> lastWrites, Long linkId) {
            this.interval = interval;
            this.lastWrites = lastWrites;
            this.linkId = linkId;
        }

        void pace() {
            Long last = lastWrites.get(linkId);
            long wait = last == null ? 0 : interval.toNanos() - (System.nanoTime() - last);
            if (wait > 0) {
                try {
                    Thread.sleep(Duration.ofNanos(wait));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        /** From when a write finished, including any retry the client made. */
        void wrote() {
            lastWrites.put(linkId, System.nanoTime());
        }
    }

    private static Set<WatchlistKey> notFound(TraktResponses.WatchlistChangeResult result) {
        Set<WatchlistKey> missing = new HashSet<>();
        if (result == null || result.notFound() == null) {
            return missing;
        }
        collect(result.notFound().movies(), TitleType.MOVIE, missing);
        collect(result.notFound().shows(), TitleType.TV_SERIES, missing);
        return missing;
    }

    private static void collect(List<TraktResponses.IdsHolder> rows, TitleType type, Set<WatchlistKey> into) {
        if (rows == null) {
            return;
        }
        for (TraktResponses.IdsHolder row : rows) {
            if (row != null && row.ids() != null && row.ids().tmdb() != null) {
                into.add(new WatchlistKey(type, row.ids().tmdb()));
            }
        }
    }

    static Optional<WatchlistKey> keyOf(TraktResponses.WatchlistEntry entry) {
        if ("movie".equals(entry.type()) && entry.movie() != null && entry.movie().ids() != null
                && entry.movie().ids().tmdb() != null) {
            return Optional.of(new WatchlistKey(TitleType.MOVIE, entry.movie().ids().tmdb()));
        }
        if ("show".equals(entry.type()) && entry.show() != null && entry.show().ids() != null
                && entry.show().ids().tmdb() != null) {
            return Optional.of(new WatchlistKey(TitleType.TV_SERIES, entry.show().ids().tmdb()));
        }
        return Optional.empty();
    }
}
