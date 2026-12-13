package com.dhuelin.dev.watchguru.streaming.watchlist;

import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Decides what a two-way watchlist sync changes, on both sides (#305).
 *
 * <p>A three-way merge: the provider's list now, Watch Guru's library now, and
 * the snapshot of titles both sides agreed on after the last sync. Comparing
 * each side with the snapshot is what tells an addition on one side from a
 * removal on the other, which comparing the two lists alone cannot.
 *
 * <p>The rules, in the order they matter:
 * <ul>
 *   <li><b>First sync is a union.</b> With no snapshot nothing can be told
 *       apart from a removal, so nothing is removed anywhere.</li>
 *   <li><b>Never downgrades.</b> A title in the library with any status other
 *       than Watchlist (watching, watched, on hold, dropped) is never put back
 *       on the Watchlist by a sync.</li>
 *   <li><b>Add beats remove.</b> A title one side removed and the other added
 *       again since the last sync stays, on both.</li>
 *   <li><b>Leaving the Watchlist here leaves it there.</b> Starting or
 *       finishing a title takes it off the provider's watchlist, as Trakt does
 *       for what it sees watched.</li>
 *   <li><b>Mass-removal guard.</b> When at least ten titles were agreed and
 *       the provider's list comes back empty or with most of them gone,
 *       nothing is removed here that run: an outage or a half-read list must
 *       not empty somebody's Watchlist. Smaller lists are not guarded, so
 *       removing the one title on a short list on Trakt still works.</li>
 * </ul>
 *
 * <p>Pure, so every rule has a unit test with no database or network.
 */
public final class WatchlistMerge {

    /** Below this many agreed titles, even an emptied list is taken at its word. */
    static final int GUARD_MIN_SNAPSHOT = 10;

    private WatchlistMerge() {
    }

    /**
     * What Watch Guru holds for one title.
     *
     * @param onWatchlist status is Watchlist; any other status counts as
     *                    "in the library, not on the Watchlist"
     * @param addedAt     when the library entry was created
     */
    public record Local(boolean onWatchlist, Instant addedAt) {
    }

    /**
     * What to change.
     *
     * @param addHere      to add to Watch Guru's Watchlist (titles not in the library at all)
     * @param removeHere   to take off Watch Guru's Watchlist
     * @param addThere     to add to the provider's watchlist
     * @param removeThere  to take off the provider's watchlist
     * @param guarded      removals here were held back by the mass-removal guard
     */
    public record Plan(Set<WatchlistKey> addHere,
                       Set<WatchlistKey> removeHere,
                       Set<WatchlistKey> addThere,
                       Set<WatchlistKey> removeThere,
                       boolean guarded) {

        public boolean isEmpty() {
            return addHere.isEmpty() && removeHere.isEmpty() && addThere.isEmpty() && removeThere.isEmpty();
        }
    }

    /**
     * @param provider   the provider's watchlist now, with when each was listed
     *                   there (null when the provider does not say)
     * @param library    Watch Guru's library now, every status
     * @param snapshot   titles both sides agreed on after the last sync, or
     *                   null before the first one
     * @param lastSyncAt when the snapshot was taken, or null
     */
    public static Plan plan(Map<WatchlistKey, Instant> provider,
                            Map<WatchlistKey, Local> library,
                            Set<WatchlistKey> snapshot,
                            Instant lastSyncAt) {
        Set<WatchlistKey> there = provider.keySet();
        Set<WatchlistKey> here = new HashSet<>();
        library.forEach((key, local) -> {
            if (local.onWatchlist()) {
                here.add(key);
            }
        });

        Set<WatchlistKey> addHere = new HashSet<>();
        Set<WatchlistKey> removeHere = new HashSet<>();
        Set<WatchlistKey> addThere = new HashSet<>();
        Set<WatchlistKey> removeThere = new HashSet<>();

        if (snapshot == null) {
            for (WatchlistKey key : there) {
                if (!library.containsKey(key)) {
                    addHere.add(key);
                }
            }
            for (WatchlistKey key : here) {
                if (!there.contains(key)) {
                    addThere.add(key);
                }
            }
            return new Plan(addHere, removeHere, addThere, removeThere, false);
        }

        // Added on the provider since the last sync.
        for (WatchlistKey key : there) {
            if (!snapshot.contains(key) && !library.containsKey(key)) {
                addHere.add(key);
            }
        }
        // Added here since the last sync.
        for (WatchlistKey key : here) {
            if (!snapshot.contains(key) && !there.contains(key)) {
                addThere.add(key);
            }
        }
        // Removed on the provider since the last sync.
        for (WatchlistKey key : snapshot) {
            if (there.contains(key) || !here.contains(key)) {
                continue;
            }
            if (after(library.get(key).addedAt(), lastSyncAt)) {
                // Removed there, but added here again since: add beats remove.
                addThere.add(key);
            } else {
                removeHere.add(key);
            }
        }
        // Gone from the Watchlist here (removed, or started or finished) since the last sync.
        for (WatchlistKey key : snapshot) {
            if (here.contains(key) || !there.contains(key)) {
                continue;
            }
            if (after(provider.get(key), lastSyncAt)) {
                // Listed there again since: add beats remove. Only comes back
                // here if it is not in the library under another status.
                if (!library.containsKey(key)) {
                    addHere.add(key);
                }
            } else {
                removeThere.add(key);
            }
        }

        boolean guarded = false;
        if (!removeHere.isEmpty() && suspicious(there, snapshot)) {
            removeHere.clear();
            guarded = true;
        }
        return new Plan(addHere, removeHere, addThere, removeThere, guarded);
    }

    /** The provider's list looks emptied rather than edited. */
    static boolean suspicious(Set<WatchlistKey> there, Set<WatchlistKey> snapshot) {
        if (snapshot.size() < GUARD_MIN_SNAPSHOT) {
            return false;
        }
        long kept = snapshot.stream().filter(there::contains).count();
        return kept * 2 < snapshot.size();
    }

    private static boolean after(Instant when, Instant lastSyncAt) {
        return when != null && lastSyncAt != null && when.isAfter(lastSyncAt);
    }
}
