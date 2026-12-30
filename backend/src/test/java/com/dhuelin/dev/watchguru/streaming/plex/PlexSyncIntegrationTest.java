package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.common.Words;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.security.credentials.StoredCredentialRepository;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Signing in with Plex and reading a server's history, end to end.
 *
 * <p>plex.tv and the server are stubbed; the state, the sealed token, the
 * matcher, the unique index and the per-server cursor are real.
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
class PlexSyncIntegrationTest {

    private static final URI SERVER = URI.create("https://1-2-3-4.abc.plex.direct:32400");
    private static final URI RELAY = URI.create("https://5-6-7-8.abc.plex.direct:8443");
    private static final long WATCHED = Instant.parse("2026-09-11T19:00:00Z").getEpochSecond();

    @MockitoBean
    private PlexClient plex;

    @MockitoSpyBean
    private com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter writer;

    @Autowired
    private PlexConnectionService connections;
    @Autowired
    private PlexSyncService sync;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private SeasonRepository seasons;
    @Autowired
    private EpisodeRepository episodes;
    @Autowired
    private WatchEventRepository watchEvents;
    @Autowired
    private WatchlistItemRepository items;
    @Autowired
    private LinkedStreamingAccountRepository accounts;
    @Autowired
    private com.dhuelin.dev.watchguru.tracking.service.WatchlistService watchlist;
    @Autowired
    private StoredCredentialRepository credentials;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired
    private com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository syncRuns;
    @Autowired
    private com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository services;

    private AppUser user;
    private Title film;
    private Title series;
    private Season season;
    private long seed;
    private long pinId;

    @BeforeEach
    void setUp() {
        seed = System.nanoTime();
        pinId = Math.abs(seed % 1_000_000_000L) + 1;
        user = users.save(new AppUser("plex-" + seed + "@example.com", "Plex watcher"));

        film = new Title(TestIds.next(), TitleType.MOVIE, "Heat " + seed);
        film.setReleaseDate(LocalDate.of(1995, 12, 15));
        film = titles.save(film);

        series = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Severance " + seed));
        season = seasons.save(new Season(series, 1));
        Episode episode = new Episode(season, 3);
        episode.setName("In Perpetuity");
        episodes.save(episode);

        when(plex.createPin()).thenReturn(new PlexResponses.Pin(pinId, "pin-code", null));
        when(plex.user("plex-token")).thenReturn(new PlexResponses.User(42L, "watcher", "Watcher"));
        when(plex.resources("plex-token")).thenReturn(List.of(ownedServer(), friendsServer()));
    }

    @Test
    @DisplayName("the sign-in page carries the PIN, and the token is sealed once approved")
    void signsIn() {
        PlexConnectionService.Authorization authorization = connections.authorize(user, null);
        assertThat(authorization.authorizeUrl())
                .startsWith("https://app.plex.tv/auth#?clientID=")
                .contains("&code=pin-code")
                .contains("forwardUrl=https%3A%2F%2Fapi.watch-guru.test%2Fapi%2Fv1%2Fstreaming%2Fplex%2Fcallback");

        LinkedStreamingAccount account = approveAndComplete(authorization);

        assertThat(account.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(account.getAccountLabel()).isEqualTo("watcher");
        assertThat(credentials.findByCredentialRef(account.getCredentialRef()).orElseThrow().getCiphertext())
                .doesNotContain("plex-token");
    }

    @Test
    @DisplayName("asking before the user approved answers not yet, and asking again later still works")
    void waitsForApproval() {
        PlexConnectionService.Authorization authorization = connections.authorize(user, null);
        when(plex.checkPin(pinId, "pin-code"))
                .thenReturn(Optional.of(new PlexResponses.Pin(pinId, "pin-code", null)));

        assertThat(connections.complete(user, authorization.state(), pinId, "pin-code")).isEmpty();
        assertThat(approveAndComplete(authorization).getStatus()).isEqualTo(LinkStatus.CONNECTED);
    }

    @Test
    @DisplayName("asking again after the sign-in finished answers with the link, not an error")
    void completeIsSafeToRepeat() {
        PlexConnectionService.Authorization authorization = connections.authorize(user, null);
        LinkedStreamingAccount first = approveAndComplete(authorization);

        assertThat(connections.complete(user, authorization.state(), pinId, "pin-code"))
                .get().extracting(LinkedStreamingAccount::getId).isEqualTo(first.getId());
    }

    @Test
    @DisplayName("a failed new sign-in is not answered with an older link")
    void doesNotPassOffAnOldLinkAsANewSignIn() {
        LinkedStreamingAccount old = connect();
        jdbc.update("update streaming_credential set updated_at = now() - interval '1 hour' "
                + "where credential_ref = ?", old.getCredentialRef());

        PlexConnectionService.Authorization again = connections.authorize(user, null);
        when(plex.checkPin(pinId, "pin-code")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> connections.complete(user, again.state(), pinId, "pin-code"))
                .isInstanceOf(PlexConnectionService.NotAvailableException.class);

        assertThatThrownBy(() -> connections.complete(user, again.state(), pinId, "pin-code"))
                .isInstanceOf(PlexConnectionService.NotAvailableException.class);
    }

    @Test
    @DisplayName("an expired sign-in is flagged so the app offers signing in again, which replaces it")
    void expiredSignInCanBeReplaced() {
        LinkedStreamingAccount account = connect();
        when(plex.resources("plex-token")).thenThrow(new PlexException("401", true));
        sync.sync(account);
        assertThat(PlexSyncService.signInExpired(reload(account))).isTrue();
        // Whatever language the app that asks is in (#540).
        assertThat(Words.in("de", () -> PlexSyncService.signInExpired(reload(account)))).isTrue();
        assertThat(Words.in("de", () -> reload(account).getLastSyncError()))
                .isEqualTo(Words.sayIn("de", "sync.plex.expired"));

        LinkedStreamingAccount again = connect();

        assertThat(again.getId()).isEqualTo(account.getId());
        assertThat(PlexSyncService.signInExpired(again)).isFalse();
        assertThat(again.getStatus()).isEqualTo(LinkStatus.CONNECTED);
    }

    @Test
    @DisplayName("a run reads oldest first and its cursor continues where the page limit stopped it")
    void continuesALongHistory() {
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, movie("101"));
        sync.sync(account);
        givenHistory(SERVER, WATCHED - 1, movieAt("104", WATCHED + 86_400));

        assertThat(sync.sync(reload(account)).orElseThrow().imported()).isEqualTo(1);
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 86_400));
    }

    @Test
    @DisplayName("when the lookup budget runs out, the run carries on from there in another round")
    void carriesOnWhenOutOfLookups() {
        LinkedStreamingAccount account = connect();
        PlexResponses.HistoryItem[] history = new PlexResponses.HistoryItem[31];
        for (int i = 0; i < 30; i++) {
            history[i] = unknownFilm(i);
        }
        history[30] = movieAt("101", WATCHED + 100);
        givenHistory(SERVER, null, history);
        // The second round asks from the second before the first title the
        // budget did not reach, and gets the rest.
        PlexResponses.HistoryItem[] rest = new PlexResponses.HistoryItem[6];
        for (int i = 25; i < 30; i++) {
            rest[i - 25] = unknownFilm(i);
        }
        rest[5] = movieAt("101", WATCHED + 100);
        givenHistory(SERVER, WATCHED + 24, rest);

        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.failed()).isEqualTo(30);
        assertThat(result.imported()).isEqualTo(1);
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 100));
        // One title named once, however many entries it had.
        assertThat(result.problems()).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("a viewing that cannot be recorded is counted as failed, and the ones after it are recorded")
    void carriesOnPastAViewingThatFails() {
        doThrow(new IllegalStateException("this one never goes in")).when(writer).write(
                any(), argThat(row -> row != null && "Severance".equals(row.titleName().split(" ")[0])),
                any(), any(), anyBoolean());
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, episode("201"), movie("101"));

        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.imported()).isEqualTo(1);
        assertThat(result.problems()).containsExactly(series.getPrimaryTitle());
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + WATCHED);
    }

    @Test
    @DisplayName("a database that is not there stops the run where it is, so that nothing is passed over")
    void stopsWithoutADatabase() {
        doThrow(new org.springframework.dao.CannotAcquireLockException("busy")).when(writer).write(
                any(), any(), any(), any(), anyBoolean());
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, episode("201"), movie("101"));

        assertThatThrownBy(() -> sync.sync(account))
                .isInstanceOf(org.springframework.dao.CannotAcquireLockException.class);

        assertThat(reload(account).getLastSyncCursor()).satisfiesAnyOf(
                cursor -> assertThat(cursor).isNull(), cursor -> assertThat(cursor).doesNotContain("server-1"));
    }

    @Test
    @DisplayName("the server's library id decides between two series of the same name")
    void matchesByTheLibrarysProviderId() {
        Title anime = new Title(TestIds.next(), TitleType.TV_SERIES, "One Piece " + seed);
        anime = titles.save(anime);
        Episode wanted = new Episode(seasons.save(new Season(anime, 21)), 5);
        episodes.save(wanted);
        titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "One Piece " + seed));

        LinkedStreamingAccount account = connect();
        PlexResponses.HistoryItem watched = new PlexResponses.HistoryItem("h1", "201", "episode",
                "Some episode", anime.getPrimaryTitle(), 21, 5, 2002, null, WATCHED, 1L,
                "/library/metadata/201", "/library/metadata/77");
        givenHistory(SERVER, null, watched);
        when(plex.externalIds(eq(SERVER), eq("server-token"), eq("/library/metadata/77")))
                .thenReturn(new PlexResponses.ExternalIds(anime.getTmdbId(), null));

        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), anime.getId())).isPresent();
    }

    @Test
    @DisplayName("each run shows how far it has got, and ends with everything read")
    void recordsProgress() {
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, movie("101"), episode("102"));

        sync.sync(account);

        var run = syncRuns.findTop10ByLinkedAccountIdOrderByStartedAtDesc(account.getId()).getFirst();
        assertThat(run.getItemsTotal()).isEqualTo(2);
        assertThat(run.getItemsProcessed()).isEqualTo(2);
        assertThat(run.getStatus()).isNotEqualTo(com.dhuelin.dev.watchguru.streaming.domain.SyncStatus.RUNNING);
    }

    @Test
    @DisplayName("a run a restart cut off is closed rather than left in progress")
    void closesInterruptedRuns() {
        LinkedStreamingAccount account = connect();
        var stuck = syncRuns.save(new com.dhuelin.dev.watchguru.streaming.domain.SyncRun(account));

        sync.closeInterruptedRuns();

        var after = syncRuns.findById(stuck.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(com.dhuelin.dev.watchguru.streaming.domain.SyncStatus.FAILED);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getErrorMessage()).isEqualTo(Words.sayIn("en", "sync.interrupted"));
        assertThat(Words.in("fr", after::getErrorMessage)).isEqualTo(Words.sayIn("fr", "sync.interrupted"));
    }

    @Test
    @DisplayName("a sign-in started by one account cannot be finished by another")
    void refusesASignInForwardedToSomebodyElse() {
        AppUser sender = users.save(new AppUser("sender-" + System.nanoTime() + "@example.com", "Sender"));
        PlexConnectionService.Authorization authorization = connections.authorize(sender, null);

        assertThatThrownBy(() -> connections.complete(user, authorization.state(), pinId, "pin-code"))
                .isInstanceOf(PlexConnectionService.NotAvailableException.class);

        verify(plex, never()).checkPin(anyLong(), anyString());
        // Spent: the sender cannot finish it now either.
        assertThatThrownBy(() -> connections.complete(sender, authorization.state(), pinId, "pin-code"))
                .isInstanceOf(PlexConnectionService.NotAvailableException.class);
        assertThat(accounts.findByUserIdAndStreamingServiceSlug(sender.getId(), PlexConnectionService.SLUG))
                .isEmpty();
    }

    @Test
    @DisplayName("a state cannot be used with a different PIN than it was issued for")
    void bindsTheStateToItsPin() {
        PlexConnectionService.Authorization authorization = connections.authorize(user, null);

        assertThatThrownBy(() -> connections.complete(user, authorization.state(), pinId + 1, "pin-code"))
                .isInstanceOf(PlexConnectionService.NotAvailableException.class);
    }

    @Test
    @DisplayName("a film and an episode from the owner's history land in the library")
    void recordsTheOwnersHistory() {
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, movie("101"), episode("102"));

        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(2);
        assertThat(eventsOf(user)).hasSize(2).allSatisfy(event ->
                assertThat(event.getOrigin()).isEqualTo(WatchOrigin.STREAMING_SYNC));
        // The webhook's identity for the same viewing, so having both is one record.
        assertThat(eventsOf(user)).anySatisfy(event ->
                assertThat(event.getOriginRef()).isEqualTo("plex:101:2026-09-11"));
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isPresent();
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isPresent();
        // Only the server this account owns is read, never a friend's.
        verify(plex, never()).history(eq(URI.create("https://9-9-9-9.def.plex.direct:32400")),
                any(), any(), anyInt());
    }

    @Test
    @DisplayName("a full sync re-reads everything, fills gaps, adds no rewatches and keeps the cursor")
    void fullSyncFillsGapsOnly() {
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, movieAt("104", WATCHED + 86_400));
        sync.sync(account);
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 86_400));

        // Older than the cursor: an ordinary sync would never see these again.
        givenHistory(SERVER, null, movie("101"), episode("102"));
        PlexSyncService.Result full = sync.sync(reload(account), true).orElseThrow();

        // The episode was missing; the film was already watched and stays one viewing.
        assertThat(full.imported()).isEqualTo(1);
        assertThat(eventsOf(user)).hasSize(2).noneSatisfy(event -> assertThat(event.isRewatch()).isTrue());
        // A full sync never sends the ordinary one back over the whole history.
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 86_400));
    }

    @Test
    @DisplayName("an ordinary sync that meets what is already here adds no rewatch, and counts it as skipped")
    void ordinarySyncMeetsWhatIsAlreadyHere() {
        LinkedStreamingAccount account = connect();
        // The episode was ticked by hand three days after the evening; the
        // film came from Trakt, which Plex scrobbles to, half an hour apart (#409).
        watchlist.logEpisodeWatched(user.getId(), onlyEpisode().getId(),
                Instant.ofEpochSecond(WATCHED + 3 * 86_400), null);
        watchlist.logMovieWatched(user.getId(), film.getId(), Instant.ofEpochSecond(WATCHED + 1_800),
                services.findBySlug("trakt").orElseThrow().getId(), WatchOrigin.STREAMING_SYNC, "trakt:" + seed);
        givenHistory(SERVER, null, movie("101"), episode("102"));

        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isZero();
        assertThat(result.skipped()).isEqualTo(2);
        assertThat(eventsOf(user)).hasSize(2).noneSatisfy(event -> assertThat(event.isRewatch()).isTrue());
    }

    @Test
    @DisplayName("a sync replaying an episode never takes a series out of Watched")
    void neverUndoesWatched() {
        LinkedStreamingAccount account = connect();
        Episode only = episodes.findAll().stream()
                .filter(e -> e.getTitle().getId().equals(series.getId())).findFirst().orElseThrow();
        WatchlistItem item = items.save(new WatchlistItem(user, series, WatchStatus.WATCHLIST));
        watchlist.logEpisodeWatched(user.getId(), only.getId(), Instant.parse("2026-01-01T20:00:00Z"), null);
        item = items.findById(item.getId()).orElseThrow();
        item.transitionTo(WatchStatus.COMPLETED);
        items.save(item);

        givenHistory(SERVER, null, episode("102"));
        sync.sync(account);

        assertThat(items.findById(item.getId()).orElseThrow().getStatus()).isEqualTo(WatchStatus.COMPLETED);
    }

    @Test
    @DisplayName("a full sync of an old episode keeps a series set to Watched without ticked episodes")
    void keepsWatchedSetWithoutEpisodes() {
        LinkedStreamingAccount account = connect();
        Episode only = onlyEpisode();
        only.setAirDate(LocalDate.of(2022, 2, 18));
        episodes.save(only);
        // Set to Watched as a whole, e.g. swiped "seen": no episode rows at all.
        WatchlistItem item = items.save(new WatchlistItem(user, series, WatchStatus.COMPLETED));

        givenHistory(SERVER, null, episode("102"));
        sync.sync(account, true);

        assertThat(items.findById(item.getId()).orElseThrow().getStatus()).isEqualTo(WatchStatus.COMPLETED);
    }

    @Test
    @DisplayName("an episode that aired after the series was finished reopens it for Up Next")
    void newSeasonReopens() {
        LinkedStreamingAccount account = connect();
        Episode only = onlyEpisode();
        only.setAirDate(LocalDate.of(2026, 9, 1));
        episodes.save(only);
        // The rest of the new season, not watched yet.
        Episode next = new Episode(season, 4);
        next.setAirDate(LocalDate.of(2026, 9, 8));
        episodes.save(next);
        WatchlistItem item = new WatchlistItem(user, series, WatchStatus.COMPLETED);
        item.setCompletedAt(Instant.parse("2025-03-01T20:00:00Z"));
        item = items.save(item);

        givenHistory(SERVER, null, episode("102"));
        sync.sync(account);

        assertThat(items.findById(item.getId()).orElseThrow().getStatus()).isEqualTo(WatchStatus.WATCHING);
    }

    @Test
    @DisplayName("what the person unwatched stays unwatched, even through a full sync")
    void fullSyncRespectsUnwatched() {
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, movie("101"), episode("102"));
        sync.sync(account);
        assertThat(eventsOf(user)).hasSize(2);

        watchlist.unmarkEpisode(user.getId(), onlyEpisode().getId());
        WatchEvent film = eventsOf(user).getFirst();
        watchlist.deleteWatchEvent(user.getId(), film.getId());
        assertThat(eventsOf(user)).isEmpty();

        PlexSyncService.Result full = sync.sync(reload(account), true).orElseThrow();

        assertThat(full.imported()).isZero();
        assertThat(eventsOf(user)).isEmpty();
    }

    @Test
    @DisplayName("a mark taken back with Undo keeps nothing out, but what was unwatched before stays so (#479)")
    void undoIsNoUnwatching() {
        LinkedStreamingAccount account = connect();
        Long episodeId = onlyEpisode().getId();
        watchlist.logEpisodeWatched(user.getId(), episodeId, null, null);
        watchlist.unmarkEpisode(user.getId(), episodeId, true);
        WatchEvent again = watchlist.logEpisodeWatched(user.getId(), episodeId, null, null);
        watchlist.deleteWatchEvent(user.getId(), again.getId(), true);
        assertThat(eventsOf(user)).isEmpty();

        givenHistory(SERVER, null, episode("102"));
        sync.sync(account);
        assertThat(eventsOf(user)).hasSize(1);

        watchlist.unmarkEpisode(user.getId(), episodeId);
        watchlist.logEpisodeWatched(user.getId(), episodeId, null, null);
        watchlist.unmarkEpisode(user.getId(), episodeId, true);
        sync.sync(reload(account), true);
        assertThat(eventsOf(user)).isEmpty();
    }

    @Test
    @DisplayName("an episode watched again on Plex after it was unwatched counts")
    void watchingAgainAfterUnwatchingCounts() {
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, episode("102"));
        sync.sync(account);
        watchlist.unmarkEpisode(user.getId(), onlyEpisode().getId());

        long later = Instant.now().plusSeconds(3_600).getEpochSecond();
        givenHistory(SERVER, null, new PlexResponses.HistoryItem("h103", "103", "episode", "In Perpetuity",
                series.getPrimaryTitle(), 1, 3, 2022, null, later, 1L));
        sync.sync(reload(account), true);

        assertThat(eventsOf(user)).hasSize(1);
    }

    private Episode onlyEpisode() {
        return episodes.findAll().stream()
                .filter(e -> e.getTitle().getId().equals(series.getId())).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("a housemate's viewing on the same server is not recorded")
    void skipsOtherAccounts() {
        LinkedStreamingAccount account = connect();
        PlexResponses.HistoryItem housemate = new PlexResponses.HistoryItem("h", "103", "movie",
                film.getPrimaryTitle(), null, null, null, 1995, null, WATCHED, 7L);
        givenHistory(SERVER, null, housemate);

        assertThat(sync.sync(account).orElseThrow().imported()).isZero();
        assertThat(eventsOf(user)).isEmpty();
    }

    @Test
    @DisplayName("the next run asks the server only for what is new, and twice is once")
    void advancesTheCursor() {
        LinkedStreamingAccount account = connect();
        givenHistory(SERVER, null, movie("101"));
        sync.sync(account);

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getLastSyncCursor()).contains("\"server-1\":" + WATCHED);

        givenHistory(SERVER, WATCHED - 1, movie("101"));
        PlexSyncService.Result second = sync.sync(after).orElseThrow();
        assertThat(second.imported()).isZero();
        assertThat(eventsOf(user)).hasSize(1);
    }

    @Test
    @DisplayName("an unreachable direct address falls back to the relay")
    void fallsBackToTheRelay() {
        LinkedStreamingAccount account = connect();
        when(plex.history(eq(SERVER), any(), any(), anyInt()))
                .thenThrow(new PlexException("timed out", false));
        givenHistory(RELAY, null, movie("101"));

        assertThat(sync.sync(account).orElseThrow().imported()).isEqualTo(1);
        assertThat(reload(account).getStatus()).isEqualTo(LinkStatus.CONNECTED);
    }

    @Test
    @DisplayName("a server that cannot be reached at all says how to fix it")
    void explainsRemoteAccess() {
        LinkedStreamingAccount account = connect();
        when(plex.history(any(), any(), any(), anyInt()))
                .thenThrow(new PlexException("timed out", false));

        sync.sync(account);

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.ERROR);
        assertThat(after.getLastSyncError()).contains("Remote Access");
    }

    @Test
    @DisplayName("an expired sign-in is reported as needing a new one")
    void reportsExpiredSignIn() {
        LinkedStreamingAccount account = connect();
        when(plex.resources("plex-token")).thenThrow(new PlexException("401", true));

        assertThat(sync.sync(account)).isEmpty();
        assertThat(reload(account).getLastSyncError()).contains("Sign in with Plex again");
    }

    @Test
    @DisplayName("disconnecting signs out at plex.tv, forgets the token, and stops syncing")
    void disconnects() {
        LinkedStreamingAccount account = connect();
        String ref = account.getCredentialRef();

        connections.disconnect(user);

        verify(plex).signOut("plex-token");
        assertThat(credentials.findByCredentialRef(ref)).isEmpty();
        assertThat(sync.sync(reload(account))).isEmpty();
    }

    private LinkedStreamingAccount connect() {
        return approveAndComplete(connections.authorize(user, null));
    }

    private LinkedStreamingAccount approveAndComplete(PlexConnectionService.Authorization authorization) {
        when(plex.checkPin(pinId, "pin-code"))
                .thenReturn(Optional.of(new PlexResponses.Pin(pinId, "pin-code", "plex-token")));
        return connections.complete(user, authorization.state(), pinId, "pin-code").orElseThrow();
    }

    private void givenHistory(URI server, Long after, PlexResponses.HistoryItem... history) {
        var container = new PlexResponses.HistoryContainer(history.length, history.length, List.of(history));
        if (after == null) {
            when(plex.history(eq(server), eq("server-token"), isNull(), eq(0))).thenReturn(container);
        } else {
            when(plex.history(eq(server), eq("server-token"), eq(after), eq(0))).thenReturn(container);
        }
    }

    private static PlexResponses.Resource ownedServer() {
        return new PlexResponses.Resource("Living room", "server", "server-1", true, "server-token",
                List.of(new PlexResponses.Connection("https://192-168-1-2.abc.plex.direct:32400", true, false),
                        new PlexResponses.Connection(RELAY.toString(), false, true),
                        new PlexResponses.Connection(SERVER.toString(), false, false)));
    }

    private static PlexResponses.Resource friendsServer() {
        return new PlexResponses.Resource("Friend", "server", "server-2", false, "friend-token",
                List.of(new PlexResponses.Connection("https://9-9-9-9.def.plex.direct:32400", false, false)));
    }

    private PlexResponses.HistoryItem unknownFilm(int i) {
        return new PlexResponses.HistoryItem("u" + i, "u" + i, "movie",
                "Nobody Has Heard Of " + seed + " part " + i, null, null, null, 1977, null,
                WATCHED + i, 1L);
    }

    private PlexResponses.HistoryItem movie(String ratingKey) {
        return movieAt(ratingKey, WATCHED);
    }

    private PlexResponses.HistoryItem movieAt(String ratingKey, long viewedAt) {
        return new PlexResponses.HistoryItem("h" + ratingKey, ratingKey, "movie", film.getPrimaryTitle(),
                null, null, null, 1995, null, viewedAt, 1L);
    }

    private PlexResponses.HistoryItem episode(String ratingKey) {
        return new PlexResponses.HistoryItem("h" + ratingKey, ratingKey, "episode", "In Perpetuity",
                series.getPrimaryTitle(), 1, 3, 2022, null, WATCHED - 3600, 1L);
    }

    private LinkedStreamingAccount reload(LinkedStreamingAccount account) {
        return accounts.findWithUserAndServiceById(account.getId()).orElseThrow();
    }

    private List<WatchEvent> eventsOf(AppUser who) {
        return watchEvents.findByUserIdOrderByWatchedAtDesc(who.getId(), PageRequest.of(0, 50))
                .getContent();
    }
}
