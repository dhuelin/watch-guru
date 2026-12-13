package com.dhuelin.dev.watchguru.streaming.watchlist;

import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.WatchlistSyncRepository;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Keeps the Watchlist here and a provider's watchlist in step, both ways
 * (#305 Trakt, #307 Plex).
 *
 * <p>Runs after a provider's history sync, so anything watched there is
 * already Watching or Watched here before the lists are compared, and only
 * when the person turned the switch on: it writes to their account there.
 * What changes is decided by {@link WatchlistMerge}; this class reads both
 * sides, applies the plan, and records the new snapshot from what actually
 * happened, so a change that failed is simply tried again next time. The
 * provider's own calls are behind {@link Provider}.
 *
 * <p>Not transactional as a whole, like the history syncs: each change here
 * is its own transaction, and one title that cannot be imported must not undo
 * the rest.
 */
@Service
public class WatchlistSyncEngine {

    private static final Logger log = LoggerFactory.getLogger(WatchlistSyncEngine.class);

    /** Catalogue imports one run may spend; the rest arrive with later runs. */
    public static final int NEW_TITLES_PER_RUN = 25;

    /** How long after holding removals back a run may confirm them. */
    public static final Duration CONFIRM_AFTER = Duration.ofMinutes(10);

    /** One provider's watchlist, as one run sees it. */
    public interface Provider {

        /** For logs: "Trakt", "Plex". */
        String name();

        /** Put on Watchlist entries this sync adds here. */
        String originRef();

        /**
         * The whole list there. Throws rather than answer with part of it: a
         * title missing from the answer looks removed.
         */
        Read read();

        /** Takes these off the list there. */
        Change remove(Set<WatchlistKey> keys, StillOn stillOn);

        /** Puts these on the list there. */
        Change add(Set<WatchlistKey> keys, StillOn stillOn);
    }

    /**
     * The list there.
     *
     * @param titles    each title with when it was put there, or null when the
     *                  provider does not say
     * @param unmatched entries that name no film or series the catalogue knows
     */
    public record Read(Map<WatchlistKey, Instant> titles, int unmatched) {
    }

    /**
     * What a set of writes there did.
     *
     * @param done         the keys the provider accepted
     * @param limitReached the provider refused more because the list is full;
     *                     what was done before still counts
     * @param notFound     titles the provider could not place
     * @param failed       the provider stopped answering part way; what was
     *                     done before still counts and is recorded, so the
     *                     next run neither repeats nor undoes it
     */
    public record Change(Set<WatchlistKey> done, boolean limitReached, int notFound, boolean failed) {

        public static final Change NONE = new Change(Set.of(), false, 0, false);

        public Change(Set<WatchlistKey> done, boolean limitReached, int notFound) {
            this(done, limitReached, notFound, false);
        }
    }

    /**
     * Checked by a provider before each write: throws when the switch was
     * turned off (or the link disconnected) meanwhile, so nothing more is
     * written there and the run's result is dropped.
     */
    @FunctionalInterface
    public interface StillOn {
        void check();
    }

    private final WatchlistSyncRepository states;
    private final WatchlistItemRepository items;
    private final WatchlistService watchlist;
    private final TitleRepository titles;
    private final Clock clock;

    public WatchlistSyncEngine(WatchlistSyncRepository states,
                               WatchlistItemRepository items,
                               WatchlistService watchlist,
                               TitleRepository titles,
                               Clock clock) {
        this.states = states;
        this.items = items;
        this.watchlist = watchlist;
        this.titles = titles;
        this.clock = clock;
    }

    /** The switch and last result for a link; a default (off) one when never set. */
    public WatchlistSync stateOf(LinkedStreamingAccount account) {
        return states.findById(account.getId()).orElseGet(() -> new WatchlistSync(account.getId()));
    }

    /** Whether the switch is on for a link, without making a row. */
    public boolean isEnabled(LinkedStreamingAccount account) {
        return states.findById(account.getId()).map(WatchlistSync::isEnabled).orElse(false);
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
     * be synced must not cost anybody their history sync. The caller runs
     * one sync per link at a time.
     */
    public void sync(LinkedStreamingAccount account, Provider provider) {
        try {
            WatchlistSync state = states.findById(account.getId()).orElse(null);
            if (state == null || !state.isEnabled()) {
                return;
            }
            run(account, provider, state);
        } catch (ObjectOptimisticLockingFailureException e) {
            // Turned off or disconnected while this run talked to the
            // provider: its result describes a sync nobody wants any more.
            log.info("{} watchlist sync for link {} was switched off mid-run; result dropped",
                    provider.name(), account.getId());
        } catch (RuntimeException e) {
            log.warn("{} watchlist sync failed for link {}: {}", provider.name(), account.getId(), e.toString());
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
            log.warn("Could not record the failed watchlist sync for link {}: {}",
                    account.getId(), e.toString());
        }
    }

    private void run(LinkedStreamingAccount account, Provider provider, WatchlistSync state) {
        Long userId = account.getUser().getId();

        Read read = provider.read();
        Map<WatchlistKey, Instant> there = read.titles();
        int unmatched = read.unmatched();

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

        // The switch may have been turned off while the provider was being read.
        if (!stillEnabled(state)) {
            return;
        }

        // Here first: nothing here depends on the provider answering.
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
                if (watchlist.addFromSync(userId, key.type(), key.tmdbId(), provider.originRef())) {
                    addedHere.add(key);
                }
            } catch (MetadataProviderException | NotFoundException e) {
                unmatched++;
                log.debug("Could not add {} from {}'s watchlist: {}", key, provider.name(), e.toString());
            } catch (DataIntegrityViolationException e) {
                // Added by the person at the same moment: it is there, which is the point.
                log.debug("{} was added here meanwhile", key);
            }
        }
        Set<WatchlistKey> removedHere = new HashSet<>();
        Set<WatchlistKey> keptHere = new HashSet<>();
        for (WatchlistKey key : plan.removeHere()) {
            try {
                if (watchlist.removeFromSync(userId, key.type(), key.tmdbId())) {
                    removedHere.add(key);
                }
            } catch (ObjectOptimisticLockingFailureException e) {
                // Changed by the person at the same moment (started, say):
                // their change wins, and the next run looks again.
                log.debug("{} changed here meanwhile; left as it is", key);
                keptHere.add(key);
            }
        }

        // Removals before additions: on a capped list they make room.
        StillOn stillOn = () -> {
            if (!stillEnabled(state)) {
                throw new ObjectOptimisticLockingFailureException(
                        WatchlistSync.class, state.getLinkedAccountId());
            }
        };
        Change removed = plan.removeThere().isEmpty() ? Change.NONE : provider.remove(plan.removeThere(), stillOn);
        // A provider that just stopped answering is not asked again this run.
        Change added = removed.failed() || plan.addThere().isEmpty()
                ? Change.NONE : provider.add(plan.addThere(), stillOn);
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
        // Still to be taken off there (the provider stopped, or refused one):
        // kept, so the next run tries again rather than reading the title as
        // newly added there and putting it back here.
        for (WatchlistKey key : plan.removeThere()) {
            if (!removed.done().contains(key)) {
                agreed.add(key);
            }
        }
        // Not taken off here (changed at the same moment): kept, so the next
        // run looks again rather than reading it as newly added here.
        agreed.addAll(keptHere);

        WatchlistSyncNotice notice = null;
        // Held back first: the next run reads it to confirm the drop.
        if (plan.guarded()) {
            notice = WatchlistSyncNotice.REMOVALS_HELD_BACK;
        } else if (removed.failed() || added.failed()) {
            notice = WatchlistSyncNotice.FAILED;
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
}
