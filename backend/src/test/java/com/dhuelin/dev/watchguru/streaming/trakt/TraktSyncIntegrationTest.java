package com.dhuelin.dev.watchguru.streaming.trakt;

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
import com.dhuelin.dev.watchguru.security.oauth.OAuthStateService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Connecting Trakt and pulling somebody's history, end to end.
 *
 * <p>Trakt itself is stubbed -- the real service needs an application
 * registration and a person to click Approve -- but everything on this side of
 * the boundary is real: the OAuth state, the sealed token, the matcher, the
 * unique index, and the cursor that decides what the next run reads.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
@TestPropertySource(properties = {
        "watch-guru.credentials.secret=c2l4dGVlbmJ5dGVzc2l4dGVlbmJ5dGVzc2l4dGVlbmI=",
        "watch-guru.trakt.client-id=test-client",
        "watch-guru.public-base-url=https://api.watch-guru.test"
})
class TraktSyncIntegrationTest {

    @MockitoBean
    private TraktClient trakt;

    @MockitoSpyBean
    private com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter writer;

    @Autowired
    private TraktConnectionService connections;
    @Autowired
    private TraktSyncService sync;
    @Autowired
    private OAuthStateService states;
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
    private StoredCredentialRepository credentials;
    @Autowired
    private WatchlistService watchlist;

    private AppUser user;
    private Title film;
    private Title series;
    private Episode inPerpetuity;
    private long seed;

    @BeforeEach
    void setUp() {
        // Not the clock: it goes into an IMDb id, a column of sixteen
        // characters, and nanoTime outgrows that on a machine up for long.
        seed = TestIds.next();
        user = users.save(new AppUser("trakt-" + seed + "@example.com", "Trakt watcher"));

        film = new Title(TestIds.next(), TitleType.MOVIE, "Heat " + seed);
        film.setImdbId("tt" + seed);
        film.setReleaseDate(LocalDate.of(1995, 12, 15));
        film.setRuntimeMinutes(170);
        film = titles.save(film);

        series = new Title(TestIds.next(), TitleType.TV_SERIES, "Severance " + seed);
        series.setImdbId("tt1" + seed);
        series = titles.save(series);
        Season season = seasons.save(new Season(series, 1));
        Episode episode = new Episode(season, 3);
        episode.setName("In Perpetuity");
        episode.setAirDate(LocalDate.of(2022, 2, 25));
        inPerpetuity = episodes.save(episode);
    }

    @Test
    @DisplayName("authorising stores a sealed token and nothing readable")
    void connectSealsTheToken() {
        LinkedStreamingAccount account = connect();

        assertThat(account.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(account.getCredentialRef()).isNotBlank();

        var row = credentials.findByCredentialRef(account.getCredentialRef()).orElseThrow();
        assertThat(row.getCiphertext()).doesNotContain("access-token-1");
    }

    @Test
    @DisplayName("authorising uses PKCE: the exchange carries the verifier whose S256 challenge was on the link (#556)")
    void authorisesWithPkce() throws Exception {
        when(trakt.exchange(eq("the-code"), any(), any()))
                .thenReturn(new TraktResponses.Token("access-token-1", "refresh-token-1",
                        Duration.ofDays(90).toSeconds(), 0L, "public", "Bearer"));

        var link = UriComponentsBuilder.fromUriString(
                connections.authorizeUrl(user, "https://api.watch-guru.test")).build().getQueryParams();
        String state = link.getFirst("state");
        String challenge = link.getFirst("code_challenge");
        assertThat(link.getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(challenge).isNotBlank();

        connections.complete(user, state, "the-code", "https://api.watch-guru.test");

        ArgumentCaptor<String> verifier = ArgumentCaptor.forClass(String.class);
        verify(trakt).exchange(eq("the-code"), eq("https://api.watch-guru.test" + TraktConnectionService.CALLBACK_PATH),
                verifier.capture());
        // RFC 7636: 43 to 128 characters of the unreserved set, and the
        // challenge is base64url (no padding) of its SHA-256.
        assertThat(verifier.getValue()).matches("[A-Za-z0-9\\-._~]{43,128}");
        assertThat(verifier.getValue()).isNotEqualTo(state);
        assertThat(link.toString()).doesNotContain(verifier.getValue());
        String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getValue().getBytes(StandardCharsets.US_ASCII)));
        assertThat(challenge).isEqualTo(expected);
    }

    @Test
    @DisplayName("two authorisations get two different verifiers")
    void eachAuthorisationHasItsOwnVerifier() {
        var first = UriComponentsBuilder.fromUriString(
                connections.authorizeUrl(user, "https://api.watch-guru.test")).build().getQueryParams();
        var second = UriComponentsBuilder.fromUriString(
                connections.authorizeUrl(user, "https://api.watch-guru.test")).build().getQueryParams();

        assertThat(first.getFirst("code_challenge")).isNotEqualTo(second.getFirst("code_challenge"));
    }

    @Test
    @DisplayName("a callback whose state was never issued connects nothing")
    void refusesAForgedCallback() {
        assertThatThrownBy(() -> connections.complete(user, "not-a-real-state", "code", null))
                .isInstanceOf(TraktConnectionService.NotAvailableException.class);

        assertThat(accounts.findByUserIdAndStreamingServiceSlug(user.getId(), "trakt")).isEmpty();
    }

    @Test
    @DisplayName("an authorisation started by one account cannot be finished by another")
    void refusesALinkForwardedToSomebodyElse() {
        // The account-linking CSRF: the sender starts a flow on their own
        // account and gets the victim to approve it. The victim's app holds the
        // victim's session, so the state names somebody other than the caller.
        AppUser sender = users.save(new AppUser("sender-" + System.nanoTime() + "@example.com", "Sender"));
        String state = states.issue(sender.getId(), "trakt", Duration.ofMinutes(10));

        assertThatThrownBy(() -> connections.complete(user, state, "the-code", null))
                .isInstanceOf(TraktConnectionService.NotAvailableException.class);

        // Nothing is connected for either of them, Trakt was never asked for a
        // token, and the state is spent so the sender cannot redeem it now.
        assertThat(accounts.findByUserIdAndStreamingServiceSlug(user.getId(), "trakt")).isEmpty();
        assertThat(accounts.findByUserIdAndStreamingServiceSlug(sender.getId(), "trakt")).isEmpty();
        verify(trakt, never()).exchange(any(), any(), any());
        assertThatThrownBy(() -> connections.complete(sender, state, "the-code", null))
                .isInstanceOf(TraktConnectionService.NotAvailableException.class);
    }

    @Test
    @DisplayName("the browser callback is handed to the app with its parameters encoded")
    void handsTheCallbackToTheApp() {
        assertThat(connections.appCallbackUri("a b&c", "s/t"))
                .isEqualTo("watchguru://trakt/callback?code=a%20b%26c&state=s/t");
    }

    @Test
    @DisplayName("a film and an episode both land in the library and the history")
    void recordsWhatTraktReports() {
        LinkedStreamingAccount account = connect();
        givenHistory(movie(11L), episode(12L));

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(2);
        assertThat(eventsOf(user)).hasSize(2).allSatisfy(event ->
                assertThat(event.getOrigin()).isEqualTo(WatchOrigin.STREAMING_SYNC));
        assertThat(eventsOf(user)).anySatisfy(event ->
                assertThat(event.getOriginRef()).isEqualTo("trakt:11"));
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isPresent();
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isPresent();
    }

    @Test
    @DisplayName("syncing the same window twice records nothing twice")
    void isIdempotent() {
        LinkedStreamingAccount account = connect();
        givenHistory(movie(11L), episode(12L));
        sync.sync(account).orElseThrow();

        TraktSyncService.Result second = sync.sync(reload(account)).orElseThrow();

        assertThat(second.imported()).isZero();
        assertThat(second.skipped()).isEqualTo(2);
        assertThat(eventsOf(user)).hasSize(2);
    }

    @Test
    @DisplayName("history that meets what was ticked by hand adds no rewatch")
    void historyMeetsWhatWasTickedByHand() {
        // Tracked by hand for a while, each a few days after the evening
        // itself; then Trakt is connected and replays the same evenings (#409).
        watchlist.logEpisodeWatched(user.getId(), inPerpetuity.getId(),
                Instant.parse("2026-09-14T07:30:00Z"), null, "tick-" + seed);
        watchlist.logMovieWatched(user.getId(), film.getId(),
                Instant.parse("2026-09-13T10:00:00Z"), null, "film-" + seed);
        LinkedStreamingAccount account = connect();
        givenHistory(movie(11L), episode(12L));

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isZero();
        assertThat(result.skipped()).isEqualTo(2);
        assertThat(result.problems()).isEmpty();
        assertThat(eventsOf(user)).hasSize(2).allSatisfy(event -> {
            assertThat(event.getOrigin()).isEqualTo(WatchOrigin.MANUAL);
            assertThat(event.isRewatch()).isFalse();
        });
    }

    @Test
    @DisplayName("the cursor moves, so the next run asks for less")
    void advancesTheCursor() {
        LinkedStreamingAccount account = connect();
        givenHistory(movie(11L));

        sync.sync(account);

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getLastSyncCursor()).isNotBlank();
        assertThat(after.getLastSyncAt()).isNotNull();
        TraktCursor cursor = TraktCursor.parse(after.getLastSyncCursor());
        // A minute before the newest viewing, and nothing older left to read.
        assertThat(cursor.from()).isEqualTo(Instant.parse("2026-09-11T18:59:00Z"));
        assertThat(cursor.older()).isNull();
    }

    @Test
    @DisplayName("a title the catalogue does not hold is counted and named, not dropped")
    void reportsWhatItCouldNotMatch() {
        LinkedStreamingAccount account = connect();
        givenHistory(new TraktResponses.HistoryItem(
                21L, Instant.parse("2026-09-11T19:00:00Z"), "scrobble", "movie",
                new TraktResponses.Movie("A Film Nobody Has Heard Of " + seed, 1977,
                        new TraktResponses.Ids(1L, null, null, null)),
                null, null));

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.problems()).hasSize(1);
        assertThat(reload(account).getLastSyncError()).contains("could not be matched");
        // Kept with its values, so each app reads it in its own language (#540).
        assertThat(Words.in("de", () -> reload(account).getLastSyncError()))
                .isEqualTo(Words.sayIn("de", "sync.unmatched", 1, result.problems().getFirst()));
        // Still connected: the connection worked, the catalogue did not have it.
        assertThat(reload(account).getStatus()).isEqualTo(LinkStatus.CONNECTED);
    }

    @Test
    @DisplayName("an expired authorisation is reported as needing a reconnect")
    void reportsExpiredAccess() {
        LinkedStreamingAccount account = connect();
        when(trakt.history(any(), any(), any(), anyInt()))
                .thenThrow(new TraktException("Trakt refused reading history with 401", true));

        assertThat(sync.sync(account)).isEmpty();

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.ERROR);
        assertThat(after.getLastSyncError()).contains("connect it again");
    }

    @Test
    @DisplayName("a token about to expire is renewed, and the new pair is what is kept")
    void renewsAnExpiringToken() {
        LinkedStreamingAccount account = connect(Duration.ofMinutes(1));
        when(trakt.refresh(eq("refresh-token-1"), any()))
                .thenReturn(new TraktResponses.Token("access-token-2", "refresh-token-2",
                        Duration.ofDays(7).toSeconds(), 0L, "public", "Bearer"));
        givenHistory();

        assertThat(sync.sync(account)).isPresent();

        verify(trakt).history(eq("access-token-2"), any(), any(), eq(1));
        // The pair Trakt issued is the one stored: the old refresh token is spent.
        assertThat(connections.accessTokenFor(reload(account))).contains("access-token-2");
        verify(trakt, times(1)).refresh(any(), any());
    }

    @Test
    @DisplayName("a renewal Trakt cannot serve just now does not stop the sync while the token still works")
    void unservedRenewalUsesTheTokenInHand() {
        LinkedStreamingAccount account = connect(Duration.ofHours(1));
        when(trakt.refresh(any(), any()))
                .thenThrow(new TraktException("Trakt could not be reached while exchanging a token", false));
        givenHistory();

        assertThat(sync.sync(account)).isPresent();

        verify(trakt).history(eq("access-token-1"), any(), any(), eq(1));
        assertThat(reload(account).getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(reload(account).getLastSyncError()).isNull();
    }

    @Test
    @DisplayName("a refused application is not the user's to fix: nobody is asked to reconnect")
    void refusedApplicationIsNotAReconnect() {
        LinkedStreamingAccount account = connect(Duration.ZERO);
        when(trakt.refresh(any(), any())).thenThrow(TraktException.fromTokenCall(HttpClientErrorException.create(
                HttpStatus.BAD_REQUEST, "Bad Request", HttpHeaders.EMPTY,
                "{\"error\":\"invalid_client\"}".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)));

        assertThat(sync.sync(account)).isEmpty();

        assertThat(reload(account).getLastSyncError())
                .contains("could not be reached").doesNotContain("connect it again");
        verify(trakt, never()).history(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("a renewal Trakt could not serve, the token already dead, is tried again and not reported as expired")
    void renewalThatCouldNotReachTraktIsNotAnExpiry() {
        LinkedStreamingAccount account = connect(Duration.ZERO);
        when(trakt.refresh(any(), any()))
                .thenThrow(new TraktException("Trakt could not be reached while exchanging a token", false));

        assertThat(sync.sync(account)).isEmpty();

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.ERROR);
        assertThat(after.getLastSyncError()).contains("could not be reached").doesNotContain("connect it again");
        verify(trakt, never()).history(any(), any(), any(), anyInt());

        // Trakt is back: the same refresh token still renews, with no reconnect.
        reset(trakt);
        when(trakt.refresh(eq("refresh-token-1"), any()))
                .thenReturn(new TraktResponses.Token("access-token-2", "refresh-token-2",
                        Duration.ofDays(7).toSeconds(), 0L, "public", "Bearer"));
        givenHistory();

        assertThat(sync.sync(reload(account))).isPresent();
        assertThat(reload(account).getStatus()).isEqualTo(LinkStatus.CONNECTED);
    }

    @Test
    @DisplayName("a renewal Trakt refuses is reported as needing a reconnect")
    void refusedRenewalNeedsAReconnect() {
        LinkedStreamingAccount account = connect(Duration.ofMinutes(1));
        when(trakt.refresh(any(), any()))
                .thenThrow(new TraktException("Trakt refused exchanging a token with 400", true));

        assertThat(sync.sync(account)).isEmpty();

        assertThat(reload(account).getLastSyncError()).contains("connect it again");
    }

    @Test
    @DisplayName("disconnecting revokes at Trakt first, then forgets the token")
    void disconnectRevokes() {
        LinkedStreamingAccount account = connect();
        String ref = account.getCredentialRef();

        connections.disconnect(user);

        verify(trakt).revoke("access-token-1");
        assertThat(credentials.findByCredentialRef(ref)).isEmpty();
        LinkedStreamingAccount after = reload(account);
        assertThat(after.getCredentialRef()).isNull();
        assertThat(after.getStatus()).isEqualTo(LinkStatus.DISCONNECTED);
        assertThat(after.isSyncEnabled()).isFalse();
    }

    @Test
    @DisplayName("a disconnected link is not synced, and Trakt is not called at all")
    void doesNotSyncADisconnectedLink() {
        LinkedStreamingAccount account = connect();
        connections.disconnect(user);

        assertThat(sync.sync(reload(account))).isEmpty();

        verify(trakt, never()).history(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("a viewing that cannot be recorded is counted, and the ones after it are recorded")
    void carriesOnPastAViewingThatFails() {
        doThrow(new IllegalStateException("this one never goes in")).when(writer).write(
                any(), argThat(row -> row != null && row.episodeId() != null), any(), any());
        LinkedStreamingAccount account = connect();
        givenHistory(episode(12L), movie(11L));

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(1);
        assertThat(eventsOf(user)).singleElement()
                .satisfies(event -> assertThat(event.getOriginRef()).isEqualTo("trakt:11"));
        assertThat(reload(account).getLastSyncCursor()).isNotNull();
    }

    @Test
    @DisplayName("a database that is not there leaves the place where it was")
    void stopsWithoutADatabase() {
        doThrow(new org.springframework.dao.CannotAcquireLockException("busy")).when(writer).write(
                any(), any(), any(), any());
        LinkedStreamingAccount account = connect();
        String before = reload(account).getLastSyncCursor();
        givenHistory(episode(12L), movie(11L));

        assertThat(sync.sync(account)).isEmpty();

        assertThat(reload(account).getLastSyncCursor()).isEqualTo(before);
    }

    /** Authorises through the real state and credential paths, with Trakt stubbed. */
    private LinkedStreamingAccount connect() {
        return connect(Duration.ofDays(90));
    }

    /** As {@link #connect()}, with an access token good for this long. */
    private LinkedStreamingAccount connect(Duration accessTokenLife) {
        when(trakt.exchange(eq("the-code"), any(), any()))
                .thenReturn(new TraktResponses.Token("access-token-1", "refresh-token-1",
                        accessTokenLife.toSeconds(), 0L, "public", "Bearer"));

        String state = states.issue(user.getId(), "trakt", Duration.ofMinutes(10));
        return connections.complete(user, state, "the-code", null);
    }

    /** One page of history; any page after the first is empty, as Trakt answers. */
    private void givenHistory(TraktResponses.HistoryItem... items) {
        when(trakt.history(any(), any(), any(), anyInt())).thenAnswer(invocation -> {
            int page = invocation.getArgument(3);
            return new TraktResponses.HistoryPage(page == 1 ? List.of(items) : List.of(), page, 1);
        });
    }

    private TraktResponses.HistoryItem movie(long id) {
        return new TraktResponses.HistoryItem(
                id, Instant.parse("2026-09-11T19:00:00Z"), "scrobble", "movie",
                new TraktResponses.Movie(film.getPrimaryTitle(), 1995,
                        new TraktResponses.Ids(1L, null, film.getImdbId(), null)),
                null, null);
    }

    private TraktResponses.HistoryItem episode(long id) {
        return new TraktResponses.HistoryItem(
                id, Instant.parse("2026-09-11T18:00:00Z"), "scrobble", "episode", null,
                new TraktResponses.Episode(1, 3, "In Perpetuity", null),
                new TraktResponses.Show(series.getPrimaryTitle(), null,
                        new TraktResponses.Ids(2L, null, series.getImdbId(), null)));
    }

    private LinkedStreamingAccount reload(LinkedStreamingAccount account) {
        return accounts.findWithUserAndServiceById(account.getId()).orElseThrow();
    }

    private List<WatchEvent> eventsOf(AppUser who) {
        return watchEvents.findByUserIdOrderByWatchedAtDesc(who.getId(), PageRequest.of(0, 50))
                .getContent();
    }
}
