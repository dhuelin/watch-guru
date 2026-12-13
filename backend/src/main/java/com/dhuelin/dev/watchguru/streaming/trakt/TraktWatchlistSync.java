package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.WatchlistSyncRepository;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistKey;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistMerge;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistSyncNotice;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Keeps the Watchlist here and the Trakt watchlist in step, both ways (#305).
 *
 * <p>Runs after a history sync, so anything watched on Trakt is already
 * Watching or Watched here before the lists are compared, and only when the
 * person turned the switch on: it writes to their Trakt account. What changes
 * is decided by {@link WatchlistMerge}; this class reads both sides, applies
 * the plan, and records the new snapshot from what actually happened, so a
 * change that failed is simply tried again next time.
 *
 * <p>Not transactional as a whole, like the history sync: each change here
 * is its own transaction, and one title that cannot be imported must not undo
 * the rest.
 */
@Service
public class TraktWatchlistSync {

    private static final Logger log = LoggerFactory.getLogger(TraktWatchlistSync.class);

    /** Catalogue imports one run may spend; the rest arrive with later runs. */
    static final int NEW_TITLES_PER_RUN = 25;

    /** Titles per call to Trakt, well inside what one request may carry. */
    private static final int BATCH = 100;

    static final String ORIGIN_REF = "trakt:watchlist";

    private final WatchlistSyncRepository states;
    private final WatchlistItemRepository items;
    private final WatchlistService watchlist;
    private final TitleRepository titles;
    private final TraktClient trakt;
    private final Clock clock;

    public TraktWatchlistSync(WatchlistSyncRepository states,
                              WatchlistItemRepository items,
                              WatchlistService watchlist,
                              TitleRepository titles,
                              TraktClient trakt,
                              Clock clock) {
        this.states = states;
        this.items = items;
        this.watchlist = watchlist;
        this.titles = titles;
        this.trakt = trakt;
        this.clock = clock;
    }

    /** The switch and last result for a link; a default (off) one when never set. */
    public WatchlistSync stateOf(LinkedStreamingAccount account) {
        return states.findById(account.getId()).orElseGet(() -> new WatchlistSync(account.getId()));
    }

    /**
     * Turns the switch on or off. Either way the snapshot is forgotten, so
     * turning it on again starts with a union and never removes anything
     * that changed while it was off.
     */
    public WatchlistSync setEnabled(LinkedStreamingAccount account, boolean enabled) {
        WatchlistSync state = stateOf(account);
        state.setEnabled(enabled);
        state.reset();
        return states.save(state);
    }

    /** Forgets everything, for a disconnect: a reconnect starts with the switch off. */
    public void forget(LinkedStreamingAccount account) {
        states.findById(account.getId()).ifPresent(states::delete);
    }

    /**
     * One sync, if the switch is on. Never throws: a watchlist that cannot
     * be synced must not cost anybody their history sync.
     */
    public void sync(LinkedStreamingAccount account, String accessToken) {
        WatchlistSync state = states.findById(account.getId()).orElse(null);
        if (state == null || !state.isEnabled()) {
            return;
        }
        try {
            run(account, accessToken, state);
        } catch (TraktException e) {
            log.warn("Trakt watchlist sync failed for link {}: {}", account.getId(), e.toString());
            state.setNote(WatchlistSyncNotice.FAILED.name());
            states.save(state);
        }
    }

    private void run(LinkedStreamingAccount account, String token, WatchlistSync state) {
        Long userId = account.getUser().getId();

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

        Map<WatchlistKey, WatchlistMerge.Local> library = new HashMap<>();
        for (WatchlistItemRepository.LibraryKey row : items.libraryKeys(userId)) {
            if (row.getTmdbId() == null) {
                continue;
            }
            library.put(new WatchlistKey(row.getTitleType(), row.getTmdbId()),
                    new WatchlistMerge.Local(row.getStatus() == WatchStatus.WATCHLIST, row.getAddedAt()));
        }

        Set<WatchlistKey> snapshot = state.getSnapshot() == null
                ? null : WatchlistKey.decodeAll(state.getSnapshot());
        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, snapshot, state.getSyncedAt());

        // Here first: cheap, and nothing here depends on Trakt answering.
        Set<WatchlistKey> addedHere = new HashSet<>();
        int lookups = 0;
        for (WatchlistKey key : plan.addHere()) {
            boolean known = titles.findByTmdbIdAndTitleType(key.tmdbId(), key.type()).isPresent();
            if (!known && lookups >= NEW_TITLES_PER_RUN) {
                continue;
            }
            if (!known) {
                lookups++;
            }
            try {
                if (watchlist.addFromSync(userId, key.type(), key.tmdbId(), ORIGIN_REF)) {
                    addedHere.add(key);
                }
            } catch (RuntimeException e) {
                unmatched++;
                log.debug("Could not add {} from Trakt's watchlist: {}", key, e.toString());
            }
        }
        Set<WatchlistKey> removedHere = new HashSet<>();
        for (WatchlistKey key : plan.removeHere()) {
            if (watchlist.removeFromSync(userId, key.type(), key.tmdbId())) {
                removedHere.add(key);
            }
        }

        WatchlistSyncNotice notice = null;
        Set<WatchlistKey> addedThere = new HashSet<>();
        try {
            addedThere = change(token, plan.addThere(), true);
        } catch (TraktException e) {
            if (!e.isLimitReached()) {
                throw e;
            }
            notice = WatchlistSyncNotice.PROVIDER_LIST_FULL;
        }
        Set<WatchlistKey> removedThere = change(token, plan.removeThere(), false);

        // What both sides hold now, from what actually happened.
        Set<WatchlistKey> thereNow = new HashSet<>(there.keySet());
        thereNow.addAll(addedThere);
        thereNow.removeAll(removedThere);
        Set<WatchlistKey> agreed = new HashSet<>();
        library.forEach((key, local) -> {
            if (local.onWatchlist() && !removedHere.contains(key) && thereNow.contains(key)) {
                agreed.add(key);
            }
        });
        for (WatchlistKey key : addedHere) {
            if (thereNow.contains(key)) {
                agreed.add(key);
            }
        }

        if (notice == null && plan.guarded()) {
            notice = WatchlistSyncNotice.REMOVALS_HELD_BACK;
        }
        if (notice == null && unmatched > 0) {
            notice = WatchlistSyncNotice.SOME_UNMATCHED;
        }

        state.setSnapshot(WatchlistKey.encodeAll(agreed));
        state.setSyncedAt(clock.instant());
        state.setAddedHere(addedHere.size());
        state.setRemovedHere(removedHere.size());
        state.setAddedThere(addedThere.size());
        state.setRemovedThere(removedThere.size());
        state.setNote(notice == null ? null : notice.name());
        states.save(state);
    }

    /** @return the keys Trakt accepted, which leaves out what it reported not found */
    private Set<WatchlistKey> change(String token, Set<WatchlistKey> keys, boolean add) {
        Set<WatchlistKey> done = new HashSet<>();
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
            TraktResponses.WatchlistChangeResult result = add
                    ? trakt.addToWatchlist(token, change)
                    : trakt.removeFromWatchlist(token, change);

            Set<WatchlistKey> missing = notFound(result);
            for (WatchlistKey key : batch) {
                if (!missing.contains(key)) {
                    done.add(key);
                }
            }
        }
        return done;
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
