package com.dhuelin.dev.watchguru.streaming.watchlist;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class WatchlistMergeTest {

    private static final Instant LAST = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant BEFORE = LAST.minusSeconds(3600);
    private static final Instant AFTER = LAST.plusSeconds(3600);

    private static final WatchlistKey A = new WatchlistKey(TitleType.MOVIE, 1);
    private static final WatchlistKey B = new WatchlistKey(TitleType.TV_SERIES, 1);
    private static final WatchlistKey C = new WatchlistKey(TitleType.MOVIE, 3);

    private final Map<WatchlistKey, Instant> there = new HashMap<>();
    private final Map<WatchlistKey, WatchlistMerge.Local> library = new HashMap<>();

    private void onWatchlistHere(WatchlistKey key, Instant addedAt) {
        library.put(key, new WatchlistMerge.Local(true, addedAt));
    }

    private void watchedHere(WatchlistKey key) {
        library.put(key, new WatchlistMerge.Local(false, BEFORE));
    }

    @Test
    @DisplayName("the first sync is a union and removes nothing")
    void firstSyncIsAUnion() {
        there.put(A, BEFORE);
        onWatchlistHere(B, BEFORE);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, null, null, false);

        assertThat(plan.addHere()).containsExactly(A);
        assertThat(plan.addThere()).containsExactly(B);
        assertThat(plan.removeHere()).isEmpty();
        assertThat(plan.removeThere()).isEmpty();
    }

    @Test
    @DisplayName("a film and a series with the same TMDB id are different titles")
    void typeIsPartOfTheKey() {
        there.put(A, BEFORE);
        onWatchlistHere(B, BEFORE);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(), LAST, false);

        assertThat(plan.addHere()).containsExactly(A);
        assertThat(plan.addThere()).containsExactly(B);
    }

    @Test
    @DisplayName("never puts a watched title back on the Watchlist")
    void neverDowngrades() {
        there.put(A, AFTER);
        watchedHere(A);

        assertThat(WatchlistMerge.plan(there, library, null, null, false).addHere()).isEmpty();
        assertThat(WatchlistMerge.plan(there, library, Set.of(), LAST, false).addHere()).isEmpty();
    }

    @Test
    @DisplayName("a removal on the provider removes it here")
    void removalThereRemovesHere() {
        onWatchlistHere(A, BEFORE);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(A), LAST, false);

        assertThat(plan.removeHere()).containsExactly(A);
        assertThat(plan.addThere()).isEmpty();
    }

    @Test
    @DisplayName("a removal here, or starting a title, removes it on the provider")
    void removalHereRemovesThere() {
        there.put(A, BEFORE);
        there.put(B, BEFORE);
        watchedHere(B);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(A, B), LAST, false);

        assertThat(plan.removeThere()).containsExactlyInAnyOrder(A, B);
        assertThat(plan.addHere()).isEmpty();
    }

    @Test
    @DisplayName("add beats remove: re-added here after a removal there stays on both")
    void reAddedHereBeatsRemovalThere() {
        onWatchlistHere(A, AFTER);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(A), LAST, false);

        assertThat(plan.removeHere()).isEmpty();
        assertThat(plan.addThere()).containsExactly(A);
    }

    @Test
    @DisplayName("add beats remove: re-listed there after a removal here comes back")
    void reListedThereBeatsRemovalHere() {
        there.put(A, AFTER);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(A), LAST, false);

        assertThat(plan.removeThere()).isEmpty();
        assertThat(plan.addHere()).containsExactly(A);
    }

    @Test
    @DisplayName("an emptied large provider list removes nothing here")
    void guardsAnEmptyList() {
        Set<WatchlistKey> snapshot = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            WatchlistKey key = new WatchlistKey(TitleType.MOVIE, 100 + i);
            snapshot.add(key);
            onWatchlistHere(key, BEFORE);
        }

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, snapshot, LAST, false);

        assertThat(plan.removeHere()).isEmpty();
        assertThat(plan.guarded()).isTrue();
    }

    @Test
    @DisplayName("an emptied list of two is held back once, then followed")
    void emptiedListIsConfirmedByTheNextRun() {
        onWatchlistHere(A, BEFORE);
        onWatchlistHere(B, BEFORE);

        WatchlistMerge.Plan first = WatchlistMerge.plan(there, library, Set.of(A, B), LAST, false);
        assertThat(first.removeHere()).isEmpty();
        assertThat(first.heldBack()).containsExactlyInAnyOrder(A, B);

        WatchlistMerge.Plan second = WatchlistMerge.plan(there, library, Set.of(A, B), LAST, true);
        assertThat(second.removeHere()).containsExactlyInAnyOrder(A, B);
        assertThat(second.guarded()).isFalse();
    }

    @Test
    @DisplayName("removing the only title on Trakt removes it here at once")
    void aSingleTitleIsNotGuarded() {
        onWatchlistHere(A, BEFORE);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(A), LAST, false);

        assertThat(plan.removeHere()).containsExactly(A);
    }

    @Test
    @DisplayName("a title this sync pushed is not mistaken for a re-add when Trakt's clock runs ahead")
    void toleratesProviderClockSkew() {
        there.put(A, LAST.plusSeconds(90));

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(A), LAST, false);

        assertThat(plan.removeThere()).containsExactly(A);
        assertThat(plan.addHere()).isEmpty();
    }

    @Test
    @DisplayName("most of a large list gone at once removes nothing here")
    void guardsAMassRemoval() {
        Set<WatchlistKey> snapshot = new HashSet<>();
        for (int i = 0; i < 12; i++) {
            WatchlistKey key = new WatchlistKey(TitleType.MOVIE, 100 + i);
            snapshot.add(key);
            onWatchlistHere(key, BEFORE);
            if (i < 4) {
                there.put(key, BEFORE);
            }
        }

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, snapshot, LAST, false);

        assertThat(plan.removeHere()).isEmpty();
        assertThat(plan.guarded()).isTrue();
    }

    @Test
    @DisplayName("a few removals from a large list go through")
    void ordinaryRemovalsAreNotGuarded() {
        Set<WatchlistKey> snapshot = new HashSet<>();
        for (int i = 0; i < 12; i++) {
            WatchlistKey key = new WatchlistKey(TitleType.MOVIE, 100 + i);
            snapshot.add(key);
            onWatchlistHere(key, BEFORE);
            if (i >= 2) {
                there.put(key, BEFORE);
            }
        }

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, snapshot, LAST, false);

        assertThat(plan.removeHere()).hasSize(2);
        assertThat(plan.guarded()).isFalse();
    }

    @Test
    @DisplayName("series emptied on the provider are held back even when the films are all there")
    void guardsEachTypeApart() {
        Set<WatchlistKey> snapshot = new HashSet<>();
        for (int i = 0; i < 30; i++) {
            WatchlistKey film = new WatchlistKey(TitleType.MOVIE, 200 + i);
            snapshot.add(film);
            onWatchlistHere(film, BEFORE);
            there.put(film, BEFORE);
        }
        for (int i = 0; i < 8; i++) {
            WatchlistKey show = new WatchlistKey(TitleType.TV_SERIES, 300 + i);
            snapshot.add(show);
            onWatchlistHere(show, BEFORE);
        }

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, snapshot, LAST, false);

        assertThat(plan.removeHere()).isEmpty();
        assertThat(plan.heldBack()).hasSize(8);
    }

    @Test
    @DisplayName("nothing changed on either side means nothing to do")
    void steadyState() {
        there.put(A, BEFORE);
        onWatchlistHere(A, BEFORE);
        there.put(C, BEFORE);
        watchedHere(C);

        WatchlistMerge.Plan plan = WatchlistMerge.plan(there, library, Set.of(A), LAST, false);

        assertThat(plan.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("a snapshot survives being written and read back")
    void snapshotRoundTrip() {
        Set<WatchlistKey> keys = Set.of(A, B, C);
        assertThat(WatchlistKey.decodeAll(WatchlistKey.encodeAll(keys))).isEqualTo(keys);
        assertThat(WatchlistKey.decodeAll("x:1 m:abc t:7")).containsExactly(new WatchlistKey(TitleType.TV_SERIES, 7));
    }
}
