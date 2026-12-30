package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.imports.service.ImportMatcher;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleSummary;
import com.dhuelin.dev.watchguru.provider.model.ProviderTitleDetail;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.security.oauth.OAuthStateService;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.domain.SyncRun;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.SyncRunRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.HttpClientErrorException;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Reading a Trakt history that is longer than one round, or that meets a
 * catalogue provider which is down (#410).
 *
 * <p>Trakt is a stand-in that answers as Trakt does: newest first, between
 * {@code start_at} and {@code end_at}, in pages counted from the newest
 * entry. Small pages and few pages a round, so that twenty viewings are a
 * long history. Everything on this side is real.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
@TestPropertySource(properties = {
        "watch-guru.credentials.secret=c2l4dGVlbmJ5dGVzc2l4dGVlbmJ5dGVzc2l4dGVlbmI=",
        "watch-guru.trakt.client-id=test-client",
        "watch-guru.public-base-url=https://api.watch-guru.test",
        "watch-guru.trakt.max-pages=2",
        "watch-guru.trakt.max-rounds=50",
        "watch-guru.trakt.round-pause=0s"
})
@Timeout(120)
class TraktHistoryReadTest {

    private static final Instant NEWEST = Instant.parse("2026-09-11T20:00:00Z");

    @MockitoBean
    private TraktClient trakt;
    @MockitoBean
    private MetadataProvider provider;
    /** The real one, watched: what is recorded already must not reach it. */
    @MockitoSpyBean
    private ImportMatcher matcher;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private TraktWatchlistSync watchlistSync;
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
    private LinkedStreamingAccountRepository accounts;
    @Autowired
    private SyncRunRepository syncRuns;

    private AppUser user;
    private Title series;
    private Season season;
    private long seed;

    /** What is on Trakt, in any order. */
    private final List<TraktResponses.HistoryItem> onTrakt = new CopyOnWriteArrayList<>();
    /** What was asked of Trakt: {@code start_at}, {@code end_at} and the page. */
    private final List<Asked> asked = new CopyOnWriteArrayList<>();
    private int pageSize;
    private boolean endInclusive;
    /** What Trakt says the page count is, given what it is: the truth, nothing (0), or a placeholder. */
    private IntUnaryOperator pageCountSaid;
    /** Whether a page past the last one repeats the last one, as one Trakt endpoint was seen to. */
    private boolean repeatsPastTheEnd;
    /** Called before each answer with the number of the call, from 1. */
    private IntConsumer beforeAnswer;
    /** Calls made to the catalogue provider. */
    private final AtomicInteger lookups = new AtomicInteger();

    private record Asked(Instant startAt, Instant endAt, int page, int lookupsSoFar) {
    }

    @BeforeEach
    void setUp() {
        // Not the clock: it goes into an IMDb id, a column of sixteen
        // characters, and nanoTime outgrows that on a machine up for long.
        seed = TestIds.next();
        user = users.save(new AppUser("trakt-long-" + seed + "@example.com", "Trakt watcher"));

        series = new Title(TestIds.next(), TitleType.TV_SERIES, "Long Runner " + seed);
        series.setImdbId("tt7" + seed);
        series = titles.save(series);
        season = seasons.save(new Season(series, 1));
        for (int number = 1; number <= 20; number++) {
            episodes.save(new Episode(season, number));
        }

        onTrakt.clear();
        asked.clear();
        lookups.set(0);
        pageSize = 3;
        endInclusive = true;
        pageCountSaid = pages -> pages;
        repeatsPastTheEnd = false;
        beforeAnswer = call -> { };
        when(trakt.exchange(eq("the-code"), any(), any()))
                .thenReturn(new TraktResponses.Token("access-token-1", "refresh-token-1",
                        Duration.ofDays(90).toSeconds(), 0L, "public", "Bearer"));
        when(trakt.history(any(), any(), any(), anyInt())).thenAnswer(invocation -> {
            Instant startAt = invocation.getArgument(1);
            Instant endAt = invocation.getArgument(2);
            int page = invocation.getArgument(3);
            asked.add(new Asked(startAt, endAt, page, lookups.get()));
            beforeAnswer.accept(asked.size());
            return answer(startAt, endAt, page);
        });
        // A provider that is there and knows nothing, unless a test says otherwise.
        when(provider.findByExternalId(any(), any(), anyString())).thenAnswer(invocation -> {
            lookups.incrementAndGet();
            return Optional.empty();
        });
        when(provider.search(anyString(), anyInt(), any())).thenAnswer(invocation -> {
            lookups.incrementAndGet();
            return new ProviderSearchPage(List.of(), 1, 0, 0);
        });
    }

    @Test
    @DisplayName("a history longer than one round arrives whole, in one run")
    void wholeHistory() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(20);
        assertThat(result.failed()).isZero();
        assertThat(result.more()).isFalse();
        assertThat(recorded()).isEqualTo(refs(1, 20));
        // Twenty viewings at three a page and two pages a round: several rounds.
        assertThat(asked.size()).isGreaterThan(6);
        // Read by moving the upper limit down, never by counting pages: a
        // page number means something else once a viewing is added or removed.
        // Only the last question asks for a second page, below the oldest
        // viewing, and gets none: that is what says the history has ended.
        assertThat(asked.subList(0, asked.size() - 1))
                .allSatisfy(question -> assertThat(question.page()).isEqualTo(1));
        assertThat(asked.getLast().page()).isEqualTo(2);
        assertThat(asked.getLast().endAt()).isEqualTo(NEWEST.minus(Duration.ofHours(19)).plusSeconds(1));
        assertThat(asked.get(0).endAt()).isNull();
        assertThat(asked.get(1).endAt()).isEqualTo(NEWEST.minus(Duration.ofHours(2)).plusSeconds(1));

        LinkedStreamingAccount after = reload(account);
        TraktCursor cursor = TraktCursor.parse(after.getLastSyncCursor());
        assertThat(cursor.from()).isEqualTo(NEWEST.minusSeconds(60));
        assertThat(cursor.older()).isNull();
        assertThat(after.getLastSyncError()).isNull();
        assertThat(after.getStatus()).isEqualTo(LinkStatus.CONNECTED);
    }

    @Test
    @DisplayName("the next run asks only for what is new")
    void nextRunAsksForWhatIsNew() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        sync.sync(account).orElseThrow();
        asked.clear();

        TraktSyncService.Result second = sync.sync(reload(account)).orElseThrow();

        assertThat(second.imported()).isZero();
        // The minute before the cursor is read again, and holds the newest viewing.
        assertThat(second.skipped()).isEqualTo(1);
        assertThat(asked.getFirst().endAt()).isNull();
        // Nothing from before the cursor is asked for, and no more than it
        // takes to see an empty page.
        assertThat(asked).hasSize(3).allSatisfy(question ->
                assertThat(question.startAt()).isEqualTo(NEWEST.minusSeconds(60)));
        assertThat(recorded()).hasSize(20);
    }

    @Test
    @DisplayName("Sync now reads one round and leaves the rest to a run in the background")
    void syncNowCarriesOnInTheBackground() throws Exception {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();

        TraktSyncService.NowResult now = sync.syncNow(account);

        // What a request can wait for: two pages. The answer says there is more.
        assertThat(now.queued()).isTrue();
        assertThat(now.result().orElseThrow().imported()).isBetween(1, 6);
        awaitIdle(account);
        assertThat(recorded()).isEqualTo(refs(1, 20));
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
    }

    @Test
    @DisplayName("a run that Trakt cuts off is carried on by the next, not started again")
    void cutOffAndCarriedOn() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        // The first round reads two pages; the second gets no answer.
        beforeAnswer = call -> {
            if (call == 3) {
                throw new TraktException("Trakt could not be reached while reading history", false);
            }
        };

        assertThat(sync.sync(account)).isEmpty();

        LinkedStreamingAccount failed = reload(account);
        assertThat(failed.getStatus()).isEqualTo(LinkStatus.ERROR);
        assertThat(failed.getLastSyncError()).contains("could not be reached");
        // Two pages of three, the second beginning with the first one's last.
        assertThat(recorded()).isEqualTo(refs(1, 5));
        TraktCursor kept = TraktCursor.parse(failed.getLastSyncCursor());
        assertThat(kept.from()).isEqualTo(NEWEST.minusSeconds(60));
        assertThat(kept.older()).isEqualTo(
                new TraktCursor.Older(null, NEWEST.minus(Duration.ofHours(4)).plusSeconds(1)));

        // Trakt is back.
        beforeAnswer = call -> { };
        asked.clear();
        TraktSyncService.Result second = sync.sync(reload(account)).orElseThrow();

        assertThat(second.imported()).isEqualTo(15);
        // Read twice: the newest viewing (the minute before the cursor) and
        // the one the first run stopped below. Not the five it had recorded.
        assertThat(second.skipped()).isEqualTo(2);
        assertThat(recorded()).isEqualTo(refs(1, 20));
        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(after.getLastSyncError()).isNull();
        assertThat(TraktCursor.parse(after.getLastSyncCursor()).older()).isNull();
    }

    @Test
    @DisplayName("a viewing removed on Trakt while a history is read does not make another fall through")
    void removedWhileReading() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        // After the first page, the newest viewing is removed on Trakt. In
        // pages counted from the top, everything below it moves up by one,
        // and "page 2" would begin one viewing too late.
        beforeAnswer = call -> {
            if (call == 2) {
                onTrakt.removeIf(item -> item.id() == 1L);
            }
        };

        sync.sync(account).orElseThrow();

        assertThat(recorded()).isEqualTo(refs(1, 20));
    }

    @ParameterizedTest(name = "Trakt''s upper limit counts the instant in: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("more viewings in one second than fit on a page are all read")
    void manyInOneSecond(boolean inclusive) {
        endInclusive = inclusive;
        LinkedStreamingAccount account = connect();
        // Five one after the other, then ten ticked at once (a whole season,
        // and not on a full second), then five more.
        for (int number = 1; number <= 5; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number - 1))));
        }
        Instant atOnce = NEWEST.minus(Duration.ofDays(1)).plusMillis(500);
        for (int number = 6; number <= 15; number++) {
            onTrakt.add(episode(number, atOnce));
        }
        for (int number = 16; number <= 20; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofDays(2)).minus(Duration.ofHours(number))));
        }

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(20);
        assertThat(recorded()).isEqualTo(refs(1, 20));
        // Within that second, and only there, pages are counted (the second
        // page asked for at the very end is the look for an empty one).
        assertThat(asked).anySatisfy(question -> assertThat(question.page()).isGreaterThan(2));
        assertThat(asked.subList(0, asked.size() - 1)).filteredOn(question -> question.page() > 1)
                .allSatisfy(question ->
                        assertThat(question.endAt()).isEqualTo(Instant.parse("2026-09-10T20:00:01Z")));
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
    }

    @ParameterizedTest(name = "Trakt says there are {0} page(s)")
    @ValueSource(ints = {0, 1, 1000})
    @DisplayName("what Trakt says about the number of pages neither ends the history early nor keeps it going")
    void pageCountIsNotGoneBy(int said) {
        // Not said at all, or a placeholder: Trakt's counts are that on some
        // endpoints, and its advice is to read until a page comes back empty.
        pageCountSaid = pages -> said;
        LinkedStreamingAccount account = connect();
        twentyEpisodes();

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(20);
        assertThat(result.more()).isFalse();
        assertThat(recorded()).isEqualTo(refs(1, 20));
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
    }

    @Test
    @DisplayName("a page past the end that repeats the last one ends the history all the same")
    void pagePastTheEndRepeats() {
        repeatsPastTheEnd = true;
        LinkedStreamingAccount account = connect();
        twentyEpisodes();

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(20);
        assertThat(result.more()).isFalse();
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
        // Ten pages of viewings, and the two questions that find the end.
        assertThat(asked.size()).isLessThanOrEqualTo(13);
    }

    @Test
    @DisplayName("a link from before this change reads the older part of its history once")
    void linkFromBefore() {
        LinkedStreamingAccount account = connect();
        // As an earlier version left it: the newest six recorded, and the
        // cursor a bare instant, a minute before the newest.
        for (int number = 1; number <= 6; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number - 1))));
        }
        sync.sync(account).orElseThrow();
        LinkedStreamingAccount old = reload(account);
        old.setLastSyncCursor(NEWEST.minusSeconds(60).toString());
        accounts.save(old);
        for (int number = 7; number <= 20; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number - 1))));
        }

        TraktSyncService.Result result = sync.sync(reload(account)).orElseThrow();

        assertThat(result.imported()).isEqualTo(14);
        assertThat(recorded()).isEqualTo(refs(1, 20));
        TraktCursor cursor = TraktCursor.parse(reload(account).getLastSyncCursor());
        assertThat(cursor.from()).isEqualTo(NEWEST.minusSeconds(60));
        assertThat(cursor.older()).isNull();

        // And only once: the run after it asks for what is new, nothing else.
        asked.clear();
        sync.sync(reload(account)).orElseThrow();
        assertThat(asked).isNotEmpty().allSatisfy(question ->
                assertThat(question.startAt()).isEqualTo(NEWEST.minusSeconds(60)));
    }

    @Test
    @DisplayName("what is recorded already is passed over without being matched again")
    void recordedIsNotMatchedAgain() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        sync.sync(account).orElseThrow();
        LinkedStreamingAccount old = reload(account);
        old.setLastSyncCursor(NEWEST.minusSeconds(60).toString());
        accounts.save(old);
        clearInvocations(matcher);
        asked.clear();

        // The whole history again, as every link from before reads it once.
        TraktSyncService.Result result = sync.sync(reload(account)).orElseThrow();

        assertThat(result.imported()).isZero();
        assertThat(result.failed()).isZero();
        // All twenty went past, and not one of them to the matcher.
        assertThat(result.skipped()).isEqualTo(20);
        assertThat(asked.size()).isGreaterThan(6);
        verify(matcher, never()).matchCounting(anyList(), anyInt());
    }

    @Test
    @DisplayName("a cursor that cannot be read: the history is read from the start, and nothing is written twice")
    void unreadableCursor() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        sync.sync(account).orElseThrow();
        LinkedStreamingAccount broken = reload(account);
        broken.setLastSyncCursor("v2;from=yesterday;before=");
        accounts.save(broken);

        TraktSyncService.Result result = sync.sync(reload(account)).orElseThrow();

        assertThat(result.imported()).isZero();
        assertThat(recorded()).isEqualTo(refs(1, 20));
        TraktCursor cursor = TraktCursor.parse(reload(account).getLastSyncCursor());
        assertThat(cursor.from()).isEqualTo(NEWEST.minusSeconds(60));
        assertThat(cursor.older()).isNull();
    }

    @Test
    @DisplayName("the catalogue provider down: the sync waits at the title and carries on from it when it is found")
    void waitsForTheCatalogueProvider() {
        LinkedStreamingAccount account = connect();
        historyAroundAnUnknownEpisode();
        // The catalogue holds twenty episodes; asked about the twenty-first,
        // it goes to its provider, which does not answer.
        when(provider.fetchDetail(any(), anyLong(), any()))
                .thenThrow(new MetadataProviderException("TMDB detail request failed", null, true));

        TraktSyncService.Result first = sync.sync(account).orElseThrow();

        // The three newer ones are in. The one that could not be looked up
        // is not "not matched": nobody knows yet. Nor is what lies behind it
        // passed over, and the run does not go on asking.
        assertThat(first.imported()).isEqualTo(3);
        assertThat(first.failed()).isZero();
        assertThat(first.more()).isFalse();
        assertThat(recorded()).isEqualTo(refs(1, 3));
        LinkedStreamingAccount waiting = reload(account);
        assertThat(waiting.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(waiting.getLastSyncError())
                .contains("catalogue could not be reached").contains(series.getPrimaryTitle());
        TraktCursor kept = TraktCursor.parse(waiting.getLastSyncCursor());
        assertThat(kept.older()).isEqualTo(
                new TraktCursor.Older(null, NEWEST.minus(Duration.ofHours(3)).plusSeconds(1)));
        assertThat(kept.held()).isNotNull();

        // The provider is back, and the catalogue has the episode.
        episodes.save(new Episode(season, 21));
        TraktSyncService.Result second = sync.sync(reload(account)).orElseThrow();

        assertThat(second.imported()).isEqualTo(4);
        assertThat(recorded()).isEqualTo(Set.of("trakt:1", "trakt:2", "trakt:3", "trakt:21",
                "trakt:4", "trakt:5", "trakt:6"));
        LinkedStreamingAccount after = reload(account);
        assertThat(after.getLastSyncError()).isNull();
        TraktCursor cursor = TraktCursor.parse(after.getLastSyncCursor());
        assertThat(cursor.older()).isNull();
        assertThat(cursor.held()).isNull();
    }

    @Test
    @DisplayName("an answer that is a failure is reported and passed over: only no answer is waited for")
    void doesNotWaitForARealAnswer() {
        LinkedStreamingAccount account = connect();
        historyAroundAnUnknownEpisode();
        when(provider.fetchDetail(any(), anyLong(), any()))
                .thenThrow(new MetadataProviderException("TMDB detail request failed: 404"));

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(6);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.problems()).containsExactly(series.getPrimaryTitle());
        TraktCursor cursor = TraktCursor.parse(reload(account).getLastSyncCursor());
        assertThat(cursor.older()).isNull();
        assertThat(cursor.held()).isNull();
    }

    @Test
    @DisplayName("a title waited for longer than the limit is given up, and the history behind it arrives")
    void givesUpAfterTheWait() {
        LinkedStreamingAccount account = connect();
        historyAroundAnUnknownEpisode();
        when(provider.fetchDetail(any(), anyLong(), any()))
                .thenThrow(new MetadataProviderException("TMDB detail request failed", null, true));
        sync.sync(account).orElseThrow();
        assertThat(recorded()).isEqualTo(refs(1, 3));

        // Still down an hour later: still waiting.
        sync.sync(reload(account)).orElseThrow();
        assertThat(recorded()).isEqualTo(refs(1, 3));

        // A day and an hour after the sync first stopped there.
        aDayLater(account);

        TraktSyncService.Result result = sync.sync(reload(account)).orElseThrow();

        assertThat(result.imported()).isEqualTo(3);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.problems()).containsExactly(series.getPrimaryTitle());
        assertThat(recorded()).isEqualTo(refs(1, 6));
        LinkedStreamingAccount after = reload(account);
        assertThat(after.getLastSyncError()).contains("could not be matched");
        TraktCursor cursor = TraktCursor.parse(after.getLastSyncCursor());
        assertThat(cursor.older()).isNull();
        // No longer waited for, and remembered as given up: another viewing
        // of that title does not hold the history up for another day.
        assertThat(cursor.held()).isNull();
        assertThat(cursor.gaveUp()).hasSize(1);

        // A run that reads everything there is and does not meet the title
        // again has nothing left to remember.
        sync.sync(reload(account)).orElseThrow();
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).gaveUp()).isEmpty();
    }

    @Test
    @DisplayName("a title given up is not waited for again after another title was waited for in between")
    void givenUpIsNotWaitedForAgain() {
        LinkedStreamingAccount account = connect();
        // An episode the catalogue has, one it has not, a film it has not,
        // another episode it has not, and one it has.
        onTrakt.add(episode(1, NEWEST));
        onTrakt.add(episode(51, NEWEST.minus(Duration.ofHours(1))));
        onTrakt.add(new TraktResponses.HistoryItem(
                900, NEWEST.minus(Duration.ofHours(2)), "watch", "movie",
                new TraktResponses.Movie("Unheard Of " + seed, 1977,
                        new TraktResponses.Ids(900L, null, "tt9" + seed, null)),
                null, null));
        onTrakt.add(episode(52, NEWEST.minus(Duration.ofHours(3))));
        onTrakt.add(episode(2, NEWEST.minus(Duration.ofHours(4))));
        // The provider gives no answer for either: the series' episodes, the film's id.
        when(provider.fetchDetail(any(), anyLong(), any()))
                .thenThrow(new MetadataProviderException("TMDB detail request failed", null, true));
        when(provider.findByExternalId(eq(TitleType.MOVIE), any(), anyString()))
                .thenThrow(new MetadataProviderException("TMDB find request failed", null, true));

        // Waits at the series (episode 51).
        sync.sync(account).orElseThrow();
        assertThat(recorded()).containsExactly("trakt:1");
        // A day on: gives the series up, and waits at the film.
        aDayLater(account);
        sync.sync(reload(account)).orElseThrow();
        TraktCursor second = TraktCursor.parse(reload(account).getLastSyncCursor());
        assertThat(second.held()).isNotNull();
        assertThat(second.gaveUp()).hasSize(1);
        assertThat(recorded()).containsExactly("trakt:1");
        // Another day on: gives the film up. Episode 52 is of the series
        // that had its day already, so what lies behind it arrives now and
        // not a day later.
        aDayLater(account);
        TraktSyncService.Result third = sync.sync(reload(account)).orElseThrow();

        assertThat(third.more()).isFalse();
        assertThat(recorded()).containsExactlyInAnyOrder("trakt:1", "trakt:2");
        TraktCursor cursor = TraktCursor.parse(reload(account).getLastSyncCursor());
        assertThat(cursor.older()).isNull();
        assertThat(cursor.held()).isNull();
        assertThat(cursor.gaveUp()).hasSize(2);
        // All of it fits the column, with every part there can be.
        assertThat(second.write().length()).isLessThan(200);
    }

    @Test
    @DisplayName("of the titles given up, the last five are remembered, and the cursor still fits its column")
    void sevenGivenUp() {
        LinkedStreamingAccount account = connect();
        onTrakt.add(episode(1, NEWEST));
        for (int number = 1; number <= 7; number++) {
            onTrakt.add(new TraktResponses.HistoryItem(
                    900 + number, NEWEST.minus(Duration.ofHours(number)), "watch", "movie",
                    new TraktResponses.Movie("Unheard Of " + seed + " " + number, 1977,
                            new TraktResponses.Ids(900L + number, null, "tt9" + seed + number, null)),
                    null, null));
        }
        onTrakt.add(episode(2, NEWEST.minus(Duration.ofHours(9))));
        when(provider.findByExternalId(eq(TitleType.MOVIE), any(), anyString()))
                .thenThrow(new MetadataProviderException("TMDB find request failed", null, true));

        // Waits at the first film, and gives one up a day.
        sync.sync(account).orElseThrow();
        int most = 0;
        for (int day = 1; day <= 7; day++) {
            aDayLater(account);
            sync.sync(reload(account)).orElseThrow();
            String stored = reload(account).getLastSyncCursor();
            most = Math.max(most, TraktCursor.parse(stored).gaveUp().size());
            assertThat(stored.length()).isLessThan(255);
        }

        assertThat(most).isEqualTo(5);
        TraktCursor cursor = TraktCursor.parse(reload(account).getLastSyncCursor());
        // The run that read to the end keeps only what it met again itself.
        assertThat(cursor.gaveUp()).containsExactly(
                TraktCursor.keyOf("tt9" + seed + 7, "MOVIE", "Unheard Of " + seed + " 7", 1977));
        assertThat(cursor.older()).isNull();
        assertThat(recorded()).contains("trakt:2");
    }

    @Test
    @DisplayName("one round spends its lookups once, however many titles are new to the catalogue")
    void oneLookupBudgetARound() {
        pageSize = 40;
        LinkedStreamingAccount account = connect();
        // Thirty films the catalogue has never held, each its own title.
        for (int number = 1; number <= 30; number++) {
            onTrakt.add(new TraktResponses.HistoryItem(
                    number, NEWEST.minus(Duration.ofHours(number - 1)), "watch", "movie",
                    new TraktResponses.Movie("Unheard Of " + seed + " " + number, 1977,
                            new TraktResponses.Ids((long) number, null, "tt9" + seed + number, null)),
                    null, null));
        }

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        // All of them asked about, none found, the history read to its end.
        assertThat(result.failed()).isEqualTo(30);
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
        // Between two questions to Trakt lies at most one round's work: 25
        // lookups, not 25 for every viewing.
        List<Integer> perRound = new ArrayList<>();
        for (int i = 1; i < asked.size(); i++) {
            perRound.add(asked.get(i).lookupsSoFar() - asked.get(i - 1).lookupsSoFar());
        }
        perRound.add(lookups.get() - asked.getLast().lookupsSoFar());
        assertThat(perRound).isNotEmpty().allSatisfy(spent -> assertThat(spent).isLessThanOrEqualTo(25));
        assertThat(perRound).contains(25);
        assertThat(asked.size()).isGreaterThan(2);
    }

    @Test
    @DisplayName("a link disconnected while its history is read stays disconnected")
    void disconnectedWhileReading() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        beforeAnswer = call -> {
            if (call == 3) {
                connections.disconnect(user);
            }
        };

        sync.sync(account);

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.DISCONNECTED);
        assertThat(after.getCredentialRef()).isNull();
        // The round under way ended; nothing was read after it.
        assertThat(asked.size()).isLessThanOrEqualTo(4);
        assertThat(recorded().size()).isLessThan(20);
    }

    @Test
    @DisplayName("while Sync now's history is read on in the background, the link says nothing needs attention")
    void syncNowSaysNothingWhileItReadsOn() throws Exception {
        LinkedStreamingAccount account = connect();
        watchlistSync.setEnabled(account, true);
        twentyEpisodes();
        // Sync now's own round asks twice; the third question is the first
        // of the run in the background, which is held there.
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        beforeAnswer = call -> {
            if (call == 3) {
                reached.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };

        try {
            TraktSyncService.NowResult now = sync.syncNow(reload(account));

            assertThat(now.queued()).isTrue();
            assertThat(reached.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(sync.isRunning(account.getId())).isTrue();
            // Both apps show this text as it is, as something to attend to.
            assertThat(reload(account).getLastSyncError()).isNull();
            // The Watchlist is compared once the history is in, not after
            // its first round: until then titles watched on Trakt are not
            // Watched here yet.
            verify(trakt, never()).watchlist(any());
        } finally {
            release.countDown();
            awaitIdle(account);
        }

        assertThat(recorded()).isEqualTo(refs(1, 20));
        assertThat(reload(account).getLastSyncError()).isNull();
        verify(trakt, atLeastOnce()).watchlist(any());
    }

    @Test
    @DisplayName("Sync now over HTTP answers that the sync carries on, and it does")
    void syncNowOverHttp() throws Exception {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();

        mvc.perform(post("/api/v1/me/streaming-accounts/trakt/sync")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.issue(user, Instant.now()).token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(true));

        awaitIdle(account);
        assertThat(recorded()).isEqualTo(refs(1, 20));
    }

    @Test
    @DisplayName("a run that used all its rounds says there is more, and the next one carries on")
    void outOfRounds() {
        LinkedStreamingAccount account = connect();
        // More than fifty rounds of two pages of three can read.
        for (int number = 21; number <= 230; number++) {
            episodes.save(new Episode(season, number));
        }
        for (int number = 1; number <= 230; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofMinutes(number))));
        }

        TraktSyncService.Result first = sync.sync(account).orElseThrow();

        assertThat(first.more()).isTrue();
        LinkedStreamingAccount stopped = reload(account);
        assertThat(stopped.getLastSyncError()).contains("more history to read");
        assertThat(stopped.getStatus()).isEqualTo(LinkStatus.CONNECTED);

        sync.sync(reload(account)).orElseThrow();

        assertThat(watchEvents.findByUserIdOrderByWatchedAtDesc(user.getId(), PageRequest.of(0, 400))
                .getContent()).hasSize(230);
        assertThat(reload(account).getLastSyncError()).isNull();
    }

    @Test
    @DisplayName("Trakt asking for a pause is not a fault of the link: the place is kept and the next sync carries on")
    void rateLimited() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        beforeAnswer = call -> {
            if (call == 3) {
                throw answered(HttpStatus.TOO_MANY_REQUESTS);
            }
        };

        TraktSyncService.Result first = sync.sync(account).orElseThrow();

        assertThat(first.imported()).isEqualTo(5);
        // Not "more": another run straight away would be refused as well.
        assertThat(first.more()).isFalse();
        LinkedStreamingAccount paused = reload(account);
        assertThat(paused.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(paused.getLastSyncError()).isNull();
        assertThat(TraktCursor.parse(paused.getLastSyncCursor()).older()).isNotNull();

        beforeAnswer = call -> { };
        sync.sync(reload(account)).orElseThrow();
        assertThat(recorded()).isEqualTo(refs(1, 20));
    }

    @Test
    @DisplayName("a second crowded with viewings is read from its first page by the next run, so one removed in between skips none")
    void crowdedSecondAcrossRuns() {
        LinkedStreamingAccount account = connect();
        // Three recent ones, seven ticked at once a day earlier, three older.
        for (int number = 1; number <= 3; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number - 1))));
        }
        Instant atOnce = NEWEST.minus(Duration.ofDays(1));
        for (int number = 11; number <= 17; number++) {
            onTrakt.add(episode(number, atOnce));
        }
        for (int number = 18; number <= 20; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofDays(2)).minus(Duration.ofHours(number))));
        }
        // Two rounds go through, the second ending two pages into that
        // second; the third round's first question gets no answer.
        beforeAnswer = call -> {
            if (call == 5) {
                throw new TraktException("Trakt could not be reached while reading history", false);
            }
        };
        assertThat(sync.sync(account)).isEmpty();
        assertThat(recorded()).contains("trakt:11", "trakt:16").doesNotContain("trakt:17");
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older())
                .isEqualTo(new TraktCursor.Older(null, atOnce.plusSeconds(1)));

        // Before the next sync, three of those plays are removed on Trakt:
        // what was the third page of that second is now its second.
        onTrakt.removeIf(item -> item.id() >= 11 && item.id() <= 13);
        beforeAnswer = call -> { };
        sync.sync(reload(account)).orElseThrow();

        Set<String> stillOnTrakt = onTrakt.stream().map(item -> "trakt:" + item.id()).collect(Collectors.toSet());
        assertThat(recorded()).containsAll(stillOnTrakt);
    }

    @Test
    @DisplayName("a run that stops inside what is new, with an older stretch still unread, loses neither")
    void stopsInWhatIsNewWithOlderUnread() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        // First run: one round, then Trakt gives no answer. The older part is left.
        beforeAnswer = call -> {
            if (call == 3) {
                throw new TraktException("Trakt could not be reached while reading history", false);
            }
        };
        assertThat(sync.sync(account)).isEmpty();
        // Six newer viewings arrive on Trakt.
        for (int number = 31; number <= 36; number++) {
            episodes.save(new Episode(season, number));
            onTrakt.add(episode(number, NEWEST.plus(Duration.ofHours(number - 30))));
        }
        // Second run: again one round, which stays inside what is new.
        asked.clear();
        assertThat(sync.sync(reload(account))).isEmpty();
        TraktCursor kept = TraktCursor.parse(reload(account).getLastSyncCursor());
        assertThat(kept.older().since()).as("down to the beginning, not to the old cursor").isNull();

        // Third run: Trakt answers.
        beforeAnswer = call -> { };
        sync.sync(reload(account)).orElseThrow();

        Set<String> all = onTrakt.stream().map(item -> "trakt:" + item.id()).collect(Collectors.toSet());
        assertThat(recorded()).isEqualTo(all);
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
    }

    @Test
    @DisplayName("the newest viewings ticked at once, more than a page of them: the history behind them is read")
    void newestSecondCrowded() {
        LinkedStreamingAccount account = connect();
        // The first page lies wholly in one second, and asking again up to
        // that second brings the same page: nothing new, and not the end.
        for (int number = 1; number <= 5; number++) {
            onTrakt.add(episode(number, NEWEST));
        }
        for (int number = 6; number <= 20; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number))));
        }

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(20);
        assertThat(recorded()).isEqualTo(refs(1, 20));
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
    }

    @Test
    @DisplayName("a run that fails part-way says on its record what it had done by then")
    void failedRunSaysWhatItDid() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        // One page is in; the second question of the first round gets no answer.
        beforeAnswer = call -> {
            if (call == 2) {
                throw new TraktException("Trakt could not be reached while reading history", false);
            }
        };

        assertThat(sync.sync(account)).isEmpty();

        SyncRun run = syncRuns.findTop10ByLinkedAccountIdOrderByStartedAtDesc(account.getId()).getFirst();
        assertThat(run.getItemsImported()).isEqualTo(3);
        assertThat(run.getErrorMessage()).contains("could not be reached");
    }

    @Test
    @DisplayName("a cursor that a viewing dated ahead of now took along before comes back to now")
    void cursorAlreadyAheadOfNow() {
        LinkedStreamingAccount account = connect();
        Instant nextMonth = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.SECONDS);
        onTrakt.add(episode(1, NEWEST));
        onTrakt.add(episode(2, nextMonth));
        sync.sync(account).orElseThrow();
        // As an earlier version left such a link: a bare instant, a minute
        // before its newest viewing, which is next month.
        LinkedStreamingAccount old = reload(account);
        old.setLastSyncCursor(nextMonth.minusSeconds(60).toString());
        accounts.save(old);

        onTrakt.add(episode(3, Instant.now().minusSeconds(20)));
        sync.sync(reload(account)).orElseThrow();
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).from())
                .isBeforeOrEqualTo(Instant.now().minusSeconds(60));

        // Not only the run that reads the older history again: the ones after it too.
        onTrakt.add(episode(4, Instant.now().minusSeconds(10)));
        sync.sync(reload(account)).orElseThrow();
        assertThat(recorded()).isEqualTo(refs(1, 4));
    }

    @Test
    @DisplayName("a viewing dated ahead of now does not take the cursor with it")
    void datedAheadOfNow() {
        LinkedStreamingAccount account = connect();
        onTrakt.add(episode(1, NEWEST));
        // A slip in a date typed by hand: next month.
        onTrakt.add(episode(2, Instant.now().plus(Duration.ofDays(30))));

        sync.sync(account).orElseThrow();

        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).from())
                .isBeforeOrEqualTo(Instant.now().minusSeconds(60));

        // Something watched just now is asked for by the next sync.
        onTrakt.add(episode(3, Instant.now().minusSeconds(20)));
        sync.sync(reload(account)).orElseThrow();
        assertThat(recorded()).isEqualTo(refs(1, 3));
    }

    @Test
    @DisplayName("a link connected again while its history is read is not told its access has expired")
    void connectedAgainWhileReading() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        AtomicBoolean revoked = new AtomicBoolean();
        beforeAnswer = call -> {
            if (call == 3) {
                // Disconnected and connected again while the second round is
                // under way. Disconnecting revokes the first token at Trakt.
                connections.disconnect(user);
                connectAgain();
                revoked.set(true);
            } else if (revoked.get()) {
                throw answered(HttpStatus.UNAUTHORIZED);
            }
        };

        assertThat(sync.sync(account)).isEmpty();

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(after.getLastSyncError()).isNull();
    }

    @Test
    @DisplayName("a run whose link was connected again stops after its round, even while its old token still works")
    void connectedAgainWhileReadingAndTheOldTokenWorks() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        // Revoking at Trakt is best effort, so the first token may go on working.
        beforeAnswer = call -> {
            if (call == 3) {
                connections.disconnect(user);
                connectAgain();
            }
        };

        sync.sync(account);

        // The link changed in the second round; nothing is asked after it,
        // and the run leaves the new connection as it found it.
        assertThat(asked).hasSize(4);
        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(after.getLastSyncError()).isNull();
    }

    @Test
    @DisplayName("a copy of the link read before it was disconnected leaves it disconnected")
    void copyFromBeforeADisconnect() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        LinkedStreamingAccount readByTheSchedule = reload(account);
        connections.disconnect(user);

        assertThat(sync.sync(readByTheSchedule)).isEmpty();

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.DISCONNECTED);
        assertThat(after.getLastSyncError()).isNull();
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("a copy of the link read before it was connected again syncs the new connection")
    void copyFromBeforeAReconnect() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        LinkedStreamingAccount readByTheSchedule = reload(account);
        connections.disconnect(user);
        connectAgain();

        TraktSyncService.Result result = sync.sync(readByTheSchedule).orElseThrow();

        assertThat(result.imported()).isEqualTo(20);
        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(after.getLastSyncError()).isNull();
    }

    @Test
    @DisplayName("after a disconnect the next connection, maybe another account's, is read from the start (#501)")
    void anotherAccountIsReadFromTheStart() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        onTrakt.removeLast();
        sync.sync(account);
        connections.disconnect(user);
        assertThat(reload(account).getLastSyncCursor()).isNull();
        onTrakt.clear();
        onTrakt.add(episode(20, NEWEST.minus(Duration.ofDays(400))));
        connectAgain();

        assertThat(sync.sync(account).orElseThrow().imported()).isEqualTo(1);
    }

    @Test
    @DisplayName("connected again without a disconnect, the same Trakt account is read on from where it was")
    void sameAccountKeepsItsPlace() {
        when(trakt.account(any())).thenReturn(Optional.of("uuid:one"));
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        sync.sync(account).orElseThrow();
        watchlistSync.setEnabled(reload(account), true);
        String place = reload(account).getLastSyncCursor();

        connectAgain();

        assertThat(reload(account).getLastSyncCursor()).isNotNull().isEqualTo(place);
        assertThat(watchlistSync.stateOf(reload(account)).isEnabled()).isTrue();
        verify(trakt, never()).revoke(any());
    }

    @Test
    @DisplayName("connected again as somebody else on Trakt, that history is read whole and that watchlist left alone (#501)")
    void anotherAccountWithoutADisconnect() {
        when(trakt.account("access-token-1")).thenReturn(Optional.of("uuid:one"));
        when(trakt.account("access-token-2")).thenReturn(Optional.of("uuid:two"));
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        onTrakt.removeLast();
        sync.sync(account).orElseThrow();
        watchlistSync.setEnabled(reload(account), true);
        onTrakt.clear();
        onTrakt.add(episode(20, NEWEST.minus(Duration.ofDays(400))));

        connectAgain();

        assertThat(watchlistSync.stateOf(reload(account)).isEnabled()).isFalse();
        verify(trakt).revoke("access-token-1");
        assertThat(sync.sync(reload(account)).orElseThrow().imported()).isEqualTo(1);
        assertThat(recorded()).isEqualTo(refs(1, 20));
    }

    @Test
    @DisplayName("the previous account's access ends only once the new connection is stored")
    void revokesAfterTheCommit() {
        when(trakt.account("access-token-1")).thenReturn(Optional.of("uuid:one"));
        when(trakt.account("access-token-2")).thenReturn(Optional.of("uuid:two"));
        LinkedStreamingAccount account = connect();
        List<String> seenByOthers = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
            // As a sync on another thread would find the link at that moment.
            seenByOthers.add(CompletableFuture.supplyAsync(() -> reload(account).getCredentialRef()).join());
            return null;
        }).when(trakt).revoke("access-token-1");

        connectAgain();

        assertThat(seenByOthers).containsExactly(reload(account).getCredentialRef())
                .doesNotContain(account.getCredentialRef());
    }

    @Test
    @DisplayName("a run refused with its old token after the link was connected again, with no disconnect, says nothing on it")
    void connectedAgainWithoutADisconnectWhileReading() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        beforeAnswer = call -> {
            if (call == 3) {
                connectAgain();
                throw answered(HttpStatus.UNAUTHORIZED);
            }
        };

        sync.sync(account);

        LinkedStreamingAccount after = reload(account);
        assertThat(after.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(after.getLastSyncError()).isNull();
        assertThat(after.getLastSyncCursor()).isNull();
    }

    @Test
    @DisplayName("when Trakt does not say who connected again, it is taken for somebody else, and no access is ended")
    void unknownAccountIsReadFromTheStart() {
        LinkedStreamingAccount account = connect();
        twentyEpisodes();
        sync.sync(account).orElseThrow();
        watchlistSync.setEnabled(reload(account), true);

        connectAgain();

        assertThat(reload(account).getLastSyncCursor()).isNull();
        assertThat(watchlistSync.stateOf(reload(account)).isEnabled()).isFalse();
        verify(trakt, never()).revoke(any());
        assertThat(sync.sync(reload(account)).orElseThrow().imported()).isZero();
        assertThat(recorded()).hasSize(20);
    }

    @Test
    @DisplayName("a film new to the catalogue is fetched by the id Trakt sends, with one lookup")
    void fetchesByTheProvidersId() {
        long id = TestIds.next();
        providerHolds(id, "Fetched " + seed);
        LinkedStreamingAccount account = connect();
        onTrakt.add(film(1, id, "tt8" + seed));

        assertThat(sync.sync(account).orElseThrow().imported()).isEqualTo(1);

        assertThat(titles.findByTmdbIdAndTitleType(id, TitleType.MOVIE)).isPresent();
        verify(provider, never()).findByExternalId(any(), any(), anyString());
    }

    @Test
    @DisplayName("an id the provider no longer has gives way to the IMDb id, asked about once for all of its viewings")
    void anIdThatIsGone() {
        long gone = TestIds.next();
        long id = TestIds.next();
        providerHolds(id, "Merged " + seed);
        when(provider.fetchDetail(eq(TitleType.MOVIE), eq(gone), any()))
                .thenThrow(new MetadataProviderException("TMDB detail request failed: 404"));
        when(provider.findByExternalId(TitleType.MOVIE, MetadataProvider.ExternalSource.IMDB, "tt8" + seed))
                .thenReturn(Optional.of(id));
        LinkedStreamingAccount account = connect();
        onTrakt.add(film(1, gone, "tt8" + seed));
        onTrakt.add(film(2, gone, "tt8" + seed));

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.failed()).isZero();
        assertThat(recorded()).isEqualTo(refs(1, 2));
        verify(provider, times(1)).fetchDetail(eq(TitleType.MOVIE), eq(gone), any());
    }

    @Test
    @DisplayName("an id the provider no longer has, with no IMDb id beside it, gives way to name and year")
    void anIdThatIsGoneAndNoOther() {
        long gone = TestIds.next();
        Title known = new Title(TestIds.next(), TitleType.MOVIE, "As Trakt Calls It " + seed);
        known.setReleaseDate(java.time.LocalDate.of(1977, 5, 25));
        titles.save(known);
        when(provider.fetchDetail(eq(TitleType.MOVIE), eq(gone), any()))
                .thenThrow(new MetadataProviderException("TMDB detail request failed: 404"));
        LinkedStreamingAccount account = connect();
        onTrakt.add(film(1, gone, null));

        assertThat(sync.sync(account).orElseThrow().imported()).isEqualTo(1);
    }

    private void providerHolds(long id, String name) {
        when(provider.fetchDetail(eq(TitleType.MOVIE), eq(id), any())).thenReturn(new ProviderTitleDetail(
                new ProviderTitleSummary(id, TitleType.MOVIE, name,
                        null, null, null, null, null, "en", null, null, null, false, List.of()),
                null, null, null, "Released", 90, null, null, null, List.of(), List.of()));
    }

    /** A viewing of a film the catalogue does not hold; the number is its Trakt id and how many days ago it was. */
    private TraktResponses.HistoryItem film(int number, long tmdbId, String imdbId) {
        return new TraktResponses.HistoryItem(
                number, NEWEST.minus(Duration.ofDays(number)), "watch", "movie",
                new TraktResponses.Movie("As Trakt Calls It " + seed, 1977,
                        new TraktResponses.Ids(5L, null, imdbId, tmdbId)),
                null, null);
    }

    /** Episodes 1 to 20, one an hour, the first the newest. */
    private void twentyEpisodes() {
        for (int number = 1; number <= 20; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number - 1))));
        }
    }

    /**
     * Three viewings, then one of an episode the catalogue does not hold
     * (number 21, which only the provider could say exists), then three more.
     */
    private void historyAroundAnUnknownEpisode() {
        for (int number = 1; number <= 3; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number - 1))));
        }
        onTrakt.add(episode(21, NEWEST.minus(Duration.ofHours(3))));
        for (int number = 4; number <= 6; number++) {
            onTrakt.add(episode(number, NEWEST.minus(Duration.ofHours(number))));
        }
    }

    /** A viewing of the series' episode with this number; its Trakt id is the number. */
    private TraktResponses.HistoryItem episode(int number, Instant watchedAt) {
        return new TraktResponses.HistoryItem(
                number, watchedAt, "scrobble", "episode", null,
                new TraktResponses.Episode(1, number, null, null),
                new TraktResponses.Show(series.getPrimaryTitle(), null,
                        new TraktResponses.Ids(2L, null, series.getImdbId(), null)));
    }

    /** As Trakt answers: newest first, between the two instants, in pages from the top. */
    private TraktResponses.HistoryPage answer(Instant startAt, Instant endAt, int page) {
        List<TraktResponses.HistoryItem> stretch = onTrakt.stream()
                .filter(item -> startAt == null || !item.watchedAt().isBefore(startAt))
                .filter(item -> endAt == null
                        || (endInclusive ? !item.watchedAt().isAfter(endAt) : item.watchedAt().isBefore(endAt)))
                .sorted(Comparator.comparing(TraktResponses.HistoryItem::watchedAt).reversed()
                        .thenComparing(TraktResponses.HistoryItem::id))
                .toList();
        int pages = Math.max(1, (stretch.size() + pageSize - 1) / pageSize);
        int from = (Math.min(page, repeatsPastTheEnd ? pages : page) - 1) * pageSize;
        List<TraktResponses.HistoryItem> items = from >= stretch.size()
                ? List.of() : List.copyOf(stretch.subList(from, Math.min(stretch.size(), from + pageSize)));
        return new TraktResponses.HistoryPage(items, page, pageCountSaid.applyAsInt(pages));
    }

    /** Moves the start of the wait a day and an hour back, as if that long had passed. */
    private void aDayLater(LinkedStreamingAccount account) {
        LinkedStreamingAccount waiting = reload(account);
        TraktCursor kept = TraktCursor.parse(waiting.getLastSyncCursor());
        assertThat(kept.held()).as("waiting at a title").isNotNull();
        waiting.setLastSyncCursor(new TraktCursor(kept.from(), kept.older(),
                new TraktCursor.Held(kept.held().title(), Instant.now().minus(Duration.ofHours(25))),
                kept.gaveUp()).write());
        accounts.save(waiting);
    }

    /** A second authorisation of the same person, with a token of its own. */
    private void connectAgain() {
        when(trakt.exchange(eq("the-code-2"), any(), any()))
                .thenReturn(new TraktResponses.Token("access-token-2", "refresh-token-2",
                        Duration.ofDays(90).toSeconds(), 0L, "public", "Bearer"));
        String state = states.issue(user.getId(), "trakt", Duration.ofMinutes(10));
        connections.complete(user, state, "the-code-2", null);
    }

    private static TraktException answered(HttpStatus status) {
        return TraktException.from("reading history", HttpClientErrorException.create(
                status, status.getReasonPhrase(), new HttpHeaders(), new byte[0], null));
    }

    private LinkedStreamingAccount connect() {
        String state = states.issue(user.getId(), "trakt", Duration.ofMinutes(10));
        return connections.complete(user, state, "the-code", null);
    }

    private LinkedStreamingAccount reload(LinkedStreamingAccount account) {
        return accounts.findWithUserAndServiceById(account.getId()).orElseThrow();
    }

    /** The Trakt viewings recorded for the user, by their reference. */
    private Set<String> recorded() {
        return watchEvents.findByUserIdOrderByWatchedAtDesc(user.getId(), PageRequest.of(0, 200))
                .getContent().stream().map(WatchEvent::getOriginRef).collect(Collectors.toSet());
    }

    private static Set<String> refs(int from, int to) {
        return java.util.stream.IntStream.rangeClosed(from, to)
                .mapToObj(number -> "trakt:" + number).collect(Collectors.toSet());
    }

    private void awaitIdle(LinkedStreamingAccount account) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (sync.isRunning(account.getId()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(sync.isRunning(account.getId())).isFalse();
    }
}
