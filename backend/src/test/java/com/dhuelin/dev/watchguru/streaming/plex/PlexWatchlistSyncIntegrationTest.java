package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.WatchlistSync;
import com.dhuelin.dev.watchguru.streaming.repository.PlexDiscoverTitleRepository;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Two-way Watchlist sync with Plex (#307), end to end on this side: plex.tv
 * and Plex Discover are stubbed; the library, the snapshot, the switch and
 * the kept Plex ids are real. The merge rules themselves are Trakt's and are
 * covered by {@code WatchlistMergeTest} and {@code TraktWatchlistSyncIntegrationTest}.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
@TestPropertySource(properties = {
        "watch-guru.credentials.secret=c2l4dGVlbmJ5dGVzc2l4dGVlbmJ5dGVzc2l4dGVlbmI=",
        "watch-guru.public-base-url=https://api.watch-guru.test",
        "watch-guru.plex.allow-private-addresses=true",
        "watch-guru.plex.round-pause=0s"
})
class PlexWatchlistSyncIntegrationTest {

    private static final String TOKEN = "plex-token";

    @MockitoBean
    private PlexClient plex;
    @MockitoBean
    private PlexDiscoverClient discover;

    @Autowired
    private PlexConnectionService connections;
    @Autowired
    private PlexSyncService sync;
    @Autowired
    private PlexWatchlistSync watchlistSync;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private WatchlistItemRepository items;
    @Autowired
    private WatchlistSyncRepository syncStates;
    @Autowired
    private PlexDiscoverTitleRepository known;

    private AppUser user;
    private long pinId;
    private Title film;
    private Title series;
    private String filmKey;
    private String seriesKey;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        pinId = Math.abs(seed % 1_000_000_000L) + 1;
        user = users.save(new AppUser("plexwl-" + seed + "@example.com", "Plex watchlister"));
        Title arrival = new Title(TestIds.next(), TitleType.MOVIE, "Arrival " + seed);
        arrival.setReleaseDate(LocalDate.of(2016, 11, 11));
        film = titles.save(arrival);
        series = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Dark " + seed));
        filmKey = "f" + seed;
        seriesKey = "s" + seed;

        watchlistSync.setCallIntervalForTests(Duration.ZERO);
        when(plex.createPin()).thenReturn(new PlexResponses.Pin(pinId, "pin-code", null));
        when(plex.user(TOKEN)).thenReturn(new PlexResponses.User(42L, "watcher", "Watcher"));
        // No server: no history to read, which the Watchlist does not need.
        when(plex.resources(TOKEN)).thenReturn(List.of());
        when(discover.metadata(TOKEN, filmKey)).thenReturn(Optional.of(item(filmKey, "movie", film)));
        when(discover.metadata(TOKEN, seriesKey)).thenReturn(Optional.of(item(seriesKey, "show", series)));
    }

    @Test
    @DisplayName("off until turned on: a sync never reads or writes the Plex Watchlist")
    void offByDefault() {
        LinkedStreamingAccount account = connect();

        sync.sync(account);

        verify(discover, never()).watchlist(any());
        assertThat(watchlistSync.stateOf(account).isEnabled()).isFalse();
    }

    @Test
    @DisplayName("turning it on merges both lists, finding the film on Plex by its TMDB id; removals travel back")
    void syncsBothWays() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        when(discover.watchlist(TOKEN)).thenReturn(List.of(listed(seriesKey, "show")));
        // A same-name film from another year comes first in Plex's answer.
        PlexDiscoverClient.Item other = new PlexDiscoverClient.Item("o" + filmKey, "movie",
                film.getPrimaryTitle(), 1990, null);
        when(discover.metadata(TOKEN, other.ratingKey())).thenReturn(Optional.of(new PlexDiscoverClient.Item(
                other.ratingKey(), "movie", other.title(), 1990,
                List.of(new PlexResponses.Guid("tmdb://1")))));
        when(discover.search(TOKEN, film.getPrimaryTitle(), true)).thenReturn(List.of(other,
                new PlexDiscoverClient.Item(filmKey, "movie", film.getPrimaryTitle(), 2016, null)));

        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        assertThat(statusHere(series)).contains(WatchStatus.WATCHLIST);
        verify(discover).add(TOKEN, filmKey);
        verify(discover, never()).add(TOKEN, other.ratingKey());
        verify(discover, never()).remove(anyString(), anyString());
        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.getAddedHere()).isEqualTo(1);
        assertThat(state.getAddedThere()).isEqualTo(1);
        assertThat(state.getNote()).isNull();
        assertThat(known.findById(filmKey)).get().extracting(k -> k.getTmdbId()).isEqualTo(film.getTmdbId());

        // Taken off here: taken off Plex, by the id read from the list.
        items.findByUserIdAndTitleId(user.getId(), series.getId()).ifPresent(items::delete);
        when(discover.watchlist(TOKEN)).thenReturn(List.of(listed(seriesKey, "show"), listed(filmKey, "movie")));
        clearInvocations(discover);
        sync.sync(reload(account));

        verify(discover).remove(TOKEN, seriesKey);
        verify(discover, never()).add(anyString(), anyString());
        // Both Plex ids were kept by the first run: nothing looked up again.
        verify(discover, never()).metadata(anyString(), anyString());
        verify(discover, never()).search(anyString(), anyString(), anyBoolean());
    }

    @Test
    @DisplayName("a title Plex cannot place is reported, never added by name alone")
    void noMatchIsReported() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        when(discover.watchlist(TOKEN)).thenReturn(List.of());
        PlexDiscoverClient.Item sameName = new PlexDiscoverClient.Item("x" + filmKey, "movie",
                film.getPrimaryTitle(), 2016, List.of(new PlexResponses.Guid("tmdb://2")));
        when(discover.search(TOKEN, film.getPrimaryTitle(), true)).thenReturn(List.of(sameName));

        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        verify(discover, never()).add(anyString(), anyString());
        assertThat(statusHere(film)).contains(WatchStatus.WATCHLIST);
        assertThat(syncStates.findById(account.getId()).orElseThrow().getNote())
                .isEqualTo(WatchlistSyncNotice.SOME_UNMATCHED.name());
    }

    @Test
    @DisplayName("a title Plex had no match for is not searched again on the next run")
    void missIsRemembered() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(film);
        when(discover.watchlist(TOKEN)).thenReturn(List.of());
        when(discover.search(TOKEN, film.getPrimaryTitle(), true)).thenReturn(List.of());

        watchlistSync.setEnabled(account, true);
        sync.sync(account);
        sync.sync(reload(account));

        verify(discover, times(1)).search(anyString(), anyString(), anyBoolean());
        assertThat(syncStates.findById(account.getId()).orElseThrow().getNote())
                .isEqualTo(WatchlistSyncNotice.SOME_UNMATCHED.name());
    }

    @Test
    @DisplayName("Plex failing part way keeps what was done, so the next run neither repeats nor undoes it")
    void partialFailureKeepsProgress() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(series);
        when(discover.watchlist(TOKEN)).thenReturn(List.of(listed(seriesKey, "show")));
        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        // Now taken off here, and a film added; Plex takes the removal, then fails.
        items.findByUserIdAndTitleId(user.getId(), series.getId()).ifPresent(items::delete);
        onWatchlistHere(film);
        when(discover.search(TOKEN, film.getPrimaryTitle(), true)).thenReturn(
                List.of(new PlexDiscoverClient.Item(filmKey, "movie", film.getPrimaryTitle(), 2016, null)));
        org.mockito.Mockito.doThrow(new PlexException("plex.tv could not be reached while adding", false))
                .when(discover).add(TOKEN, filmKey);
        sync.sync(reload(account));

        verify(discover).remove(TOKEN, seriesKey);
        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.getNote()).isEqualTo(WatchlistSyncNotice.FAILED.name());
        assertThat(state.getRemovedThere()).isEqualTo(1);

        // Next run: Plex works again. The series stays off both lists; the film goes to Plex.
        org.mockito.Mockito.doNothing().when(discover).add(TOKEN, filmKey);
        when(discover.watchlist(TOKEN)).thenReturn(List.of());
        clearInvocations(discover);
        sync.sync(reload(account));

        assertThat(statusHere(series)).isEmpty();
        verify(discover).add(TOKEN, filmKey);
        assertThat(syncStates.findById(account.getId()).orElseThrow().getNote()).isNull();
    }

    @Test
    @DisplayName("a removal Plex did not take stays agreed, so the title is not put back here")
    void unfinishedRemovalIsNotUndone() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(series);
        when(discover.watchlist(TOKEN)).thenReturn(List.of(listed(seriesKey, "show")));
        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        items.findByUserIdAndTitleId(user.getId(), series.getId()).ifPresent(items::delete);
        org.mockito.Mockito.doThrow(new PlexException("plex.tv could not be reached while removing", false))
                .when(discover).remove(TOKEN, seriesKey);
        sync.sync(reload(account));
        assertThat(statusHere(series)).isEmpty();

        // Still on Plex next time: taken off there again, not added back here.
        org.mockito.Mockito.doNothing().when(discover).remove(TOKEN, seriesKey);
        clearInvocations(discover);
        sync.sync(reload(account));

        assertThat(statusHere(series)).isEmpty();
        verify(discover).remove(TOKEN, seriesKey);
    }

    @Test
    @DisplayName("a Plex entry with no TMDB id is reported and never reads as a removal")
    void unknownEntryIsNotARemoval() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(series);
        String odd = "z" + seriesKey;
        when(discover.metadata(TOKEN, odd)).thenReturn(Optional.of(
                new PlexDiscoverClient.Item(odd, "show", "Odd", null, List.of(new PlexResponses.Guid("tvdb://5")))));
        when(discover.watchlist(TOKEN)).thenReturn(List.of(listed(seriesKey, "show"), listed(odd, "show")));

        watchlistSync.setEnabled(account, true);
        sync.sync(account);
        sync.sync(reload(account));

        assertThat(statusHere(series)).contains(WatchStatus.WATCHLIST);
        verify(discover, never()).remove(anyString(), anyString());
        assertThat(syncStates.findById(account.getId()).orElseThrow().getNote())
                .isEqualTo(WatchlistSyncNotice.SOME_UNMATCHED.name());
        assertThat(known.findById(odd)).get().extracting(k -> k.getTmdbId()).isNull();
    }

    @Test
    @DisplayName("a Watchlist that cannot be read changes nothing and says so")
    void failedReadChangesNothing() {
        LinkedStreamingAccount account = connect();
        onWatchlistHere(series);
        when(discover.watchlist(TOKEN)).thenReturn(List.of(listed(seriesKey, "show")));
        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        when(discover.watchlist(TOKEN)).thenThrow(new PlexException("plex.tv refused reading your Watchlist "
                + "with 500", false));
        sync.sync(reload(account));

        assertThat(statusHere(series)).contains(WatchStatus.WATCHLIST);
        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.getNote()).isEqualTo(WatchlistSyncNotice.FAILED.name());
        assertThat(state.getSnapshot()).isNotNull();
    }

    @Test
    @DisplayName("signing out of Plex turns the switch off and forgets the snapshot")
    void disconnectForgets() {
        LinkedStreamingAccount account = connect();
        when(discover.watchlist(TOKEN)).thenReturn(List.of());
        watchlistSync.setEnabled(account, true);
        sync.sync(account);

        connections.disconnect(user);

        WatchlistSync state = syncStates.findById(account.getId()).orElseThrow();
        assertThat(state.isEnabled()).isFalse();
        assertThat(state.getSnapshot()).isNull();
    }

    @Test
    @DisplayName("asking during a run queues exactly one more run after it")
    void queuesOneMoreRun() throws Exception {
        LinkedStreamingAccount account = connect();
        when(discover.watchlist(TOKEN)).thenReturn(List.of());
        watchlistSync.setEnabled(account, true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        when(plex.resources(TOKEN)).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 1) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return List.of();
        });

        assertThat(sync.syncSoon(account.getId())).isTrue();
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        sync.syncSoonOrAfter(account.getId());
        sync.syncSoonOrAfter(account.getId());
        release.countDown();

        long deadline = System.currentTimeMillis() + 10_000;
        while ((reads.get() < 2 || sync.isRunning(account.getId())) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        Thread.sleep(200);
        assertThat(reads.get()).isEqualTo(2);
        assertThat(sync.isRunning(account.getId())).isFalse();
    }

    private LinkedStreamingAccount connect() {
        PlexConnectionService.Authorization authorization = connections.authorize(user, null);
        when(plex.checkPin(pinId, "pin-code"))
                .thenReturn(Optional.of(new PlexResponses.Pin(pinId, "pin-code", TOKEN)));
        return connections.complete(user, authorization.state(), pinId, "pin-code").orElseThrow();
    }

    private LinkedStreamingAccount reload(LinkedStreamingAccount account) {
        return connections.find(user).filter(a -> a.getId().equals(account.getId())).orElseThrow();
    }

    private void onWatchlistHere(Title title) {
        items.save(new WatchlistItem(user, title, WatchStatus.WATCHLIST));
    }

    private Optional<WatchStatus> statusHere(Title title) {
        return items.findByUserIdAndTitleId(user.getId(), title.getId()).map(WatchlistItem::getStatus);
    }

    private static PlexDiscoverClient.Item listed(String ratingKey, String type) {
        return new PlexDiscoverClient.Item(ratingKey, type, "Listed", null, null);
    }

    private static PlexDiscoverClient.Item item(String ratingKey, String type, Title title) {
        return new PlexDiscoverClient.Item(ratingKey, type, title.getPrimaryTitle(), null,
                List.of(new PlexResponses.Guid("imdb://tt1"), new PlexResponses.Guid("tmdb://" + title.getTmdbId())));
    }
}
