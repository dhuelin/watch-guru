package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.security.oauth.OAuthStateService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.WatchlistSyncRepository;
import com.dhuelin.dev.watchguru.streaming.watchlist.WatchlistSyncNotice;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.HttpClientErrorException;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Two-way Watchlist sync with Trakt (#305), end to end on this side: Trakt is
 * stubbed, the library, the snapshot and the switch are real.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
@TestPropertySource(properties = {
        "watch-guru.credentials.secret=c2l4dGVlbmJ5dGVzc2l4dGVlbmJ5dGVzc2l4dGVlbmI=",
        "watch-guru.trakt.client-id=test-client",
        "watch-guru.trakt.client-secret=test-secret",
        "watch-guru.public-base-url=https://api.watch-guru.test"
})
class TraktWatchlistSyncIntegrationTest {

    @MockitoBean
    private TraktClient trakt;

    @Autowired
    private TraktConnectionService connections;
    @Autowired
    private TraktSyncService sync;
    @Autowired
    private TraktWatchlistSync watchlistSync;
    @Autowired
    private OAuthStateService states;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private WatchlistItemRepository items;
    @Autowired
    private WatchlistSyncRepository syncStates;

    private AppUser user;
    private Title film;
    private Title series;
    private Title watched;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("wl-" + seed + "@example.com", "Watchlist syncer"));
        film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Arrival " + seed));
        series = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Dark " + seed));
        watched = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Heat " + seed));

        watchlistSync.setWriteIntervalForTests(Duration.ZERO);
        when(trakt.history(any(), any(), any(), anyInt()))
                .thenReturn(new TraktResponses.HistoryPage(List.of(), 1, 1));
        when(trakt.addToWatchlist(any(), any())).thenReturn(new TraktResponses.WatchlistChangeResult(null));
        when(trakt.removeFromWatchlist(any(), any())).thenReturn(new TraktResponses.WatchlistChangeResult(null));
    }

    @Test
    @DisplayName("off until turned on: a sync never reads or writes Trakt's watchlist")
    void offByDefault() {
        LinkedStreamingAccount account = connect();

        sync.sync(account);

        verify(trakt, never()).watchlist(any());
        verify(trakt, never()).addToWatchlist(any(), any());
        assertThat(watchlistSync.stateOf(account).isEnabled()).isFalse();
    }

    @Test
    @DisplayName("turning it on merges both lists, then removals travel both ways")
    void syncsBothWays() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        givenTraktWatchlist(show(series, "2026-11-01T10:00:00Z"));

        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        // Union: the series came here, the film went to Trakt.
        assertThat(statusHere(series)).contains(WatchStatus.WATCHLIST);
        ArgumentCaptor<TraktResponses.WatchlistChange> added =
                ArgumentCaptor.forClass(TraktResponses.WatchlistChange.class);
        verify(trakt).addToWatchlist(any(), added.capture());
        assertThat(added.getValue().movies()).extracting(m -> m.ids().tmdb()).containsExactly(film.getTmdbId());
        verify(trakt, never()).removeFromWatchlist(any(), any());

        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.getAddedHere()).isEqualTo(1);
        assertThat(state.getAddedThere()).isEqualTo(1);
        assertThat(state.getSnapshot()).isNotBlank();

        // Next run: the series was removed on Trakt, the film is there now.
        clearInvocations(trakt);
        givenTraktWatchlist(movie(film, "2026-11-02T10:00:00Z"));
        sync.sync(reload(account));

        assertThat(statusHere(series)).isEmpty();
        assertThat(statusHere(film)).contains(WatchStatus.WATCHLIST);
        verify(trakt, never()).addToWatchlist(any(), any());

        // Next run: the film was started here, so it leaves Trakt's watchlist.
        clearInvocations(trakt);
        WatchlistItem item = items.findByUserIdAndTitleId(user.getId(), film.getId()).orElseThrow();
        item.transitionTo(WatchStatus.WATCHING);
        items.save(item);
        sync.sync(reload(account));

        ArgumentCaptor<TraktResponses.WatchlistChange> removed =
                ArgumentCaptor.forClass(TraktResponses.WatchlistChange.class);
        verify(trakt).removeFromWatchlist(any(), removed.capture());
        assertThat(removed.getValue().movies()).extracting(m -> m.ids().tmdb()).containsExactly(film.getTmdbId());
        assertThat(statusHere(film)).contains(WatchStatus.WATCHING);
    }

    @Test
    @DisplayName("a title watched here is never put back on the Watchlist")
    void neverDowngrades() {
        LinkedStreamingAccount account = connect();
        WatchlistItem item = new WatchlistItem(user, watched, WatchStatus.COMPLETED);
        items.save(item);
        givenTraktWatchlist(movie(watched, "2026-11-01T10:00:00Z"));

        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        assertThat(statusHere(watched)).contains(WatchStatus.COMPLETED);
    }

    @Test
    @DisplayName("a full Trakt watchlist is reported, and nothing here is lost")
    void reportsAFullList() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        givenTraktWatchlist();
        when(trakt.addToWatchlist(any(), any())).thenThrow(TraktException.from("adding to the watchlist",
                HttpClientErrorException.create(HttpStatusCode.valueOf(420), "Limit", HttpHeaders.EMPTY,
                        new byte[0], null)));

        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.getNote()).isEqualTo(WatchlistSyncNotice.PROVIDER_LIST_FULL.name());
        assertThat(statusHere(film)).contains(WatchStatus.WATCHLIST);
    }

    @Test
    @DisplayName("turned off while a sync reads Trakt: it stays off and nothing is written")
    void switchedOffMidRun() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        watchlistSync.setEnabled(account, true);
        when(trakt.watchlist(any())).thenAnswer(invocation -> {
            watchlistSync.setEnabled(reload(account), false);
            return List.of(show(series, "2026-11-01T10:00:00Z"));
        });

        sync.sync(account);

        assertThat(watchlistSync.stateOf(account).isEnabled()).isFalse();
        assertThat(statusHere(series)).isEmpty();
        verify(trakt, never()).addToWatchlist(any(), any());
    }

    @Test
    @DisplayName("a failure while writing to Trakt is reported and the switch stays on")
    void reportsAFailure() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        givenTraktWatchlist();
        when(trakt.addToWatchlist(any(), any())).thenThrow(TraktException.from("adding to the watchlist",
                HttpClientErrorException.create(HttpStatusCode.valueOf(500), "Oops", HttpHeaders.EMPTY,
                        new byte[0], null)));

        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.isEnabled()).isTrue();
        assertThat(state.getNote()).isEqualTo(WatchlistSyncNotice.FAILED.name());
        assertThat(statusHere(film)).contains(WatchStatus.WATCHLIST);
    }

    @Test
    @DisplayName("an emptied Trakt watchlist is held back once, then followed")
    void guardHoldsBackOnceThenFollows() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        onWatchlistHere(watched);
        givenTraktWatchlist(movie(film, "2026-11-01T10:00:00Z"), movie(watched, "2026-11-01T10:00:00Z"));
        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        givenTraktWatchlist();
        sync.sync(reload(account));
        assertThat(statusHere(film)).contains(WatchStatus.WATCHLIST);
        assertThat(syncStates.findById(account.getId()).orElseThrow().getNote())
                .isEqualTo(WatchlistSyncNotice.REMOVALS_HELD_BACK.name());
        verify(trakt, never()).addToWatchlist(any(), any());

        // A run seconds later does not confirm it: a bad read can repeat that fast.
        sync.sync(reload(account));
        assertThat(statusHere(film)).contains(WatchStatus.WATCHLIST);

        // A later look that sees the same does. (Both entries are backdated
        // too, or they would count as re-added here since that sync.)
        for (Title title : List.of(film, watched)) {
            WatchlistItem entry = items.findByUserIdAndTitleId(user.getId(), title.getId()).orElseThrow();
            entry.setAddedAt(Instant.now().minus(Duration.ofHours(2)));
            items.save(entry);
        }
        WatchlistSync held = syncStates.findById(account.getId()).orElseThrow();
        held.setSyncedAt(Instant.now().minus(Duration.ofHours(1)));
        syncStates.save(held);
        sync.sync(reload(account));
        assertThat(statusHere(film)).isEmpty();
        assertThat(statusHere(watched)).isEmpty();
    }

    @Test
    @DisplayName("one sync per connection: a second waits its turn, a background request follows")
    void oneRunPerConnection() throws Exception {
        LinkedStreamingAccount account = connect();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger historyReads = new AtomicInteger();
        when(trakt.history(any(), any(), any(), anyInt())).thenAnswer(invocation -> {
            if (historyReads.incrementAndGet() == 1) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return new TraktResponses.HistoryPage(List.of(), 1, 1);
        });

        Thread first = Thread.ofVirtual().start(() -> sync.sync(account));
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(sync.isRunning(account.getId())).isTrue();
        assertThat(sync.sync(reload(account))).isEmpty();
        sync.syncInBackground(account.getId());
        sync.syncInBackground(account.getId());

        release.countDown();
        first.join(10_000);
        long deadline = System.currentTimeMillis() + 10_000;
        while ((historyReads.get() < 2 || sync.isRunning(account.getId()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }

        // The skipped call read nothing; the two background requests made one run.
        assertThat(historyReads.get()).isEqualTo(2);
        assertThat(sync.isRunning(account.getId())).isFalse();
    }

    @Test
    @DisplayName("Sync now during a run queues exactly one more run after it")
    void syncNowDuringARunQueuesOneMore() throws Exception {
        LinkedStreamingAccount account = connect();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger historyReads = new AtomicInteger();
        when(trakt.history(any(), any(), any(), anyInt())).thenAnswer(invocation -> {
            if (historyReads.incrementAndGet() == 1) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return new TraktResponses.HistoryPage(List.of(), 1, 1);
        });

        Thread first = Thread.ofVirtual().start(() -> sync.sync(account));
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

        TraktSyncService.NowResult tapped = sync.syncNow(reload(account));
        TraktSyncService.NowResult again = sync.syncNow(reload(account));
        assertThat(tapped.queued()).isTrue();
        assertThat(tapped.result()).isEmpty();
        assertThat(again.queued()).isTrue();

        release.countDown();
        first.join(10_000);
        long deadline = System.currentTimeMillis() + 10_000;
        while ((historyReads.get() < 2 || sync.isRunning(account.getId()))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(historyReads.get()).isEqualTo(2);

        // With nothing going, Sync now runs at once.
        TraktSyncService.NowResult idle = sync.syncNow(reload(account));
        assertThat(idle.queued()).isFalse();
        assertThat(idle.result()).isPresent();
        assertThat(historyReads.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("disconnecting forgets the switch, so a reconnect starts with it off")
    void disconnectForgets() {
        LinkedStreamingAccount account = connect();
        watchlistSync.setEnabled(account, true);

        connections.disconnect(user);

        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.isEnabled()).isFalse();
        assertThat(state.getSnapshot()).isNull();
    }

    @Test
    @DisplayName("turned off while writing to Trakt: the run's result is dropped and it stays off")
    void switchedOffWhileWriting() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        givenTraktWatchlist();
        watchlistSync.setEnabled(account, true);
        when(trakt.addToWatchlist(any(), any())).thenAnswer(invocation -> {
            watchlistSync.setEnabled(reload(account), false);
            return new TraktResponses.WatchlistChangeResult(null);
        });

        sync.sync(account);

        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.isEnabled()).isFalse();
        assertThat(state.getSnapshot()).isNull();
    }

    @Test
    @DisplayName("disconnected, reconnected and turned on mid-run: the old run cannot write over the new state")
    void reconnectMidRunKeepsTheNewState() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        givenTraktWatchlist();
        watchlistSync.setEnabled(account, true);
        when(trakt.addToWatchlist(any(), any())).thenAnswer(invocation -> {
            connections.disconnect(user);
            LinkedStreamingAccount again = connect();
            watchlistSync.setEnabled(again, true);
            return new TraktResponses.WatchlistChangeResult(null);
        });

        sync.sync(account);

        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.isEnabled()).isTrue();
        assertThat(state.getSnapshot()).isNull();
        assertThat(state.getSyncedAt()).isNull();
    }

    @Test
    @DisplayName("turning it on twice does not start over with a union")
    void turningOnAgainChangesNothing() {
        LinkedStreamingAccount account = connect();
        givenTraktWatchlist(movie(film, "2026-11-01T10:00:00Z"));
        watchlistSync.setEnabled(account, true);
        sync.sync(account);
        String snapshot = syncStates.findById(account.getId()).orElseThrow().getSnapshot();

        watchlistSync.setEnabled(reload(account), true);

        assertThat(syncStates.findById(account.getId()).orElseThrow().getSnapshot()).isEqualTo(snapshot);
    }

    @Test
    @DisplayName("removals go to Trakt before additions, and titles Trakt cannot place are reported")
    void removesBeforeAddingAndReportsNotFound() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        onWatchlistHere(series);
        givenTraktWatchlist(movie(film, "2026-11-01T10:00:00Z"), show(series, "2026-11-01T10:00:00Z"));
        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        // The film is started here; a new title is put on the Watchlist here
        // that Trakt does not know.
        WatchlistItem item = items.findByUserIdAndTitleId(user.getId(), film.getId()).orElseThrow();
        item.transitionTo(WatchStatus.WATCHING);
        items.save(item);
        onWatchlistHere(watched);
        when(trakt.addToWatchlist(any(), any())).thenReturn(new TraktResponses.WatchlistChangeResult(
                new TraktResponses.NotFound(List.of(new TraktResponses.IdsHolder(
                        new TraktResponses.Ids(null, null, null, watched.getTmdbId()))), List.of())));
        clearInvocations(trakt);

        sync.sync(reload(account));

        InOrder order = inOrder(trakt);
        order.verify(trakt).removeFromWatchlist(any(), any());
        order.verify(trakt).addToWatchlist(any(), any());
        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.getAddedThere()).isZero();
        assertThat(state.getNote()).isEqualTo(WatchlistSyncNotice.SOME_UNMATCHED.name());
    }

    /** As the job and the controller do: each sync gets the link as it is now. */
    private LinkedStreamingAccount reload(LinkedStreamingAccount account) {
        return connections.find(user).orElseThrow();
    }

    private Optional<WatchStatus> statusHere(Title title) {
        return items.findByUserIdAndTitleId(user.getId(), title.getId()).map(WatchlistItem::getStatus);
    }

    private void onWatchlistHere(Title title) {
        items.save(new WatchlistItem(user, title, WatchStatus.WATCHLIST));
    }

    private void givenTraktWatchlist(TraktResponses.WatchlistEntry... entries) {
        when(trakt.watchlist(any())).thenReturn(List.of(entries));
    }

    private static TraktResponses.WatchlistEntry movie(Title title, String listedAt) {
        return new TraktResponses.WatchlistEntry("movie", Instant.parse(listedAt),
                new TraktResponses.Movie(title.getPrimaryTitle(), null,
                        new TraktResponses.Ids(1L, null, null, title.getTmdbId())),
                null);
    }

    private static TraktResponses.WatchlistEntry show(Title title, String listedAt) {
        return new TraktResponses.WatchlistEntry("show", Instant.parse(listedAt), null,
                new TraktResponses.Show(title.getPrimaryTitle(), null,
                        new TraktResponses.Ids(2L, null, null, title.getTmdbId())));
    }

    private LinkedStreamingAccount connect() {
        when(trakt.exchange(eq("the-code"), any()))
                .thenReturn(new TraktResponses.Token("access-token-1", "refresh-token-1",
                        Duration.ofDays(90).toSeconds(), 0L, "public", "Bearer"));
        String state = states.issue(user.getId(), "trakt", Duration.ofMinutes(10));
        return connections.complete(user, state, "the-code", null);
    }
}
