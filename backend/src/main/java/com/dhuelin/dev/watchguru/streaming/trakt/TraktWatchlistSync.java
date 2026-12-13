package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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

    /** How long after holding removals back a run may confirm them. */
    static final Duration CONFIRM_AFTER = Duration.ofMinutes(10);

    private final WatchlistSyncRepository states;
    private final WatchlistItemRepository items;
    private final WatchlistService watchlist;
    private final TitleRepository titles;
    private final TraktClient trakt;
    private final Clock clock;

    /**
     * When each link last wrote to Trakt, so one run's first write is paced
     * against the previous run's last; see {@link Pacer}.
     */
    private final Map<Long, Long> lastWrite = new ConcurrentHashMap<>();

    /** One write a second, Trakt's limit; shorter in tests. */
    private Duration writeInterval = Duration.ofMillis(1100);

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

    void setWriteIntervalForTests(Duration interval) {
        this.writeInterval = interval;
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
        try {
            return applyEnabled(account, enabled);
        } catch (ObjectOptimisticLockingFailureException | DataIntegrityViolationException e) {
            // A run saved its result between the read and the write, or a
            // second request created the row first: the person's choice
            // still wins, on the row as it is now.
            return applyEnabled(account, enabled);
        }
    }

    private WatchlistSync applyEnabled(LinkedStreamingAccount account, boolean enabled) {
        WatchlistSync state = stateOf(account);
        if (state.getVersion() == null && !enabled) {
            return state;
        }
        if (state.getVersion() != null && state.isEnabled() == enabled) {
            // A repeat (a retry, say) changes nothing: resetting here would
            // turn the next run back into a union and undo removals.
            return state;
        }
        state.setEnabled(enabled);
        state.reset();
        return states.save(state);
    }


    /**
     * One sync, if the switch is on. Never throws: a watchlist that cannot
     * be synced must not cost anybody their history sync. Called only from
     * {@link TraktSyncService#sync}, which runs one sync per link at a time.
     */
    public void sync(LinkedStreamingAccount account, String accessToken) {
        syncOnce(account, accessToken);
    }

    private void syncOnce(LinkedStreamingAccount account, String accessToken) {
        try {
            WatchlistSync state = states.findById(account.getId()).orElse(null);
            if (state == null || !state.isEnabled()) {
                return;
            }
            run(account, accessToken, state);
        } catch (ObjectOptimisticLockingFailureException e) {
            // Turned off or disconnected while this run talked to Trakt: its
            // result describes a sync nobody wants any more.
            log.info("Trakt watchlist sync for link {} was switched off mid-run; result dropped",
                    account.getId());
        } catch (RuntimeException e) {
            log.warn("Trakt watchlist sync failed for link {}: {}", account.getId(), e.toString());
            noteFailure(account);
        }
    }

    /** Puts FAILED on the screen, if the switch is on, for a run that never got this far. */
    public void noteFailure(LinkedStreamingAccount account) {
        try {
            states.findById(account.getId()).filter(WatchlistSync::isEnabled).ifPresent(fresh -> {
                fresh.setNote(WatchlistSyncNotice.FAILED.name());
                states.save(fresh);
            });
        } catch (RuntimeException e) {
            log.warn("Could not record the failed Trakt watchlist sync for link {}: {}",
                    account.getId(), e.toString());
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
        // Confirmed only by a later look, not by a run seconds after the one
        // that held back: a transient empty read can repeat that quickly.
        boolean confirmed = WatchlistSyncNotice.REMOVALS_HELD_BACK.name().equals(state.getNote())
                && state.getSyncedAt() != null
                && state.getSyncedAt().isBefore(clock.instant().minus(CONFIRM_AFTER));
        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, snapshot, state.getSyncedAt(), confirmed);

        // The switch may have been turned off while Trakt was being read.
        if (!stillEnabled(state)) {
            return;
        }

        // Here first: nothing here depends on Trakt answering.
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
            } catch (MetadataProviderException | NotFoundException e) {
                unmatched++;
                log.debug("Could not add {} from Trakt's watchlist: {}", key, e.toString());
            } catch (DataIntegrityViolationException e) {
                // Added by the person at the same moment: it is there, which is the point.
                log.debug("{} was added here meanwhile", key);
            }
        }
        Set<WatchlistKey> removedHere = new HashSet<>();
        for (WatchlistKey key : plan.removeHere()) {
            try {
                if (watchlist.removeFromSync(userId, key.type(), key.tmdbId())) {
                    removedHere.add(key);
                }
            } catch (ObjectOptimisticLockingFailureException e) {
                // Changed by the person at the same moment (started, say):
                // their change wins, and the next run looks again.
                log.debug("{} changed here meanwhile; left as it is", key);
            }
        }

        // Removals before additions: on a capped free list they make room.
        Pacer pacer = new Pacer(writeInterval, lastWrite, account.getId());
        Change removed = change(token, plan.removeThere(), false, pacer, state);
        Change added = change(token, plan.addThere(), true, pacer, state);
        unmatched += added.notFound();

        // What both sides hold now, from what actually happened.
        Set<WatchlistKey> thereNow = new HashSet<>(there.keySet());
        thereNow.addAll(added.done());
        thereNow.removeAll(removed.done());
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
        // Held back, not agreed away: kept so the next run can confirm the drop.
        agreed.addAll(plan.heldBack());

        WatchlistSyncNotice notice = null;
        // Held back first: the next run reads it to confirm the drop.
        if (plan.guarded()) {
            notice = WatchlistSyncNotice.REMOVALS_HELD_BACK;
        } else if (added.limitReached()) {
            notice = WatchlistSyncNotice.PROVIDER_LIST_FULL;
        } else if (unmatched > 0) {
            notice = WatchlistSyncNotice.SOME_UNMATCHED;
        }

        state.setSnapshot(WatchlistKey.encodeAll(agreed));
        state.setSyncedAt(clock.instant());
        state.setAddedHere(addedHere.size());
        state.setRemovedHere(removedHere.size());
        state.setAddedThere(added.done().size());
        state.setRemovedThere(removed.done().size());
        state.setNote(notice == null ? null : notice.name());
        // Fails with an optimistic-lock error if the switch changed meanwhile.
        states.save(state);
    }

    private boolean stillEnabled(WatchlistSync state) {
        return states.findById(state.getLinkedAccountId())
                .filter(WatchlistSync::isEnabled)
                .filter(fresh -> Objects.equals(fresh.getVersion(), state.getVersion()))
                .isPresent();
    }

    /**
     * What a batch of writes to Trakt did.
     *
     * @param done         the keys Trakt accepted, leaving out what it reported not found
     * @param limitReached Trakt refused a batch because the list is full; the
     *                     batches before it still count
     * @param notFound     titles Trakt could not place
     */
    private record Change(Set<WatchlistKey> done, boolean limitReached, int notFound) {
    }

    private Change change(String token, Set<WatchlistKey> keys, boolean add, Pacer pacer,
                          WatchlistSync state) {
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
            if (!stillEnabled(state)) {
                throw new ObjectOptimisticLockingFailureException(
                        WatchlistSync.class, state.getLinkedAccountId());
            }
            pacer.pace();
            TraktResponses.WatchlistChangeResult result;
            try {
                result = add
                        ? trakt.addToWatchlist(token, change)
                        : trakt.removeFromWatchlist(token, change);
            } catch (TraktException e) {
                if (add && e.isLimitReached()) {
                    return new Change(done, true, notFound);
                }
                throw e;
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
        return new Change(done, false, notFound);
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
