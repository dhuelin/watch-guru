package com.dhuelin.dev.watchguru.streaming.trakt;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.security.oauth.OAuthStateService;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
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
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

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
@Testcontainers
@Import(PostgresTestConfig.class)
@TestPropertySource(properties = {
        "watch-guru.credentials.secret=c2l4dGVlbmJ5dGVzc2l4dGVlbmJ5dGVzc2l4dGVlbmI=",
        "watch-guru.trakt.client-id=test-client",
        "watch-guru.trakt.client-secret=test-secret",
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
    private boolean saysPageCount;
    /** Called before each answer with the number of the call, from 1. */
    private IntConsumer beforeAnswer;
    /** Calls made to the catalogue provider. */
    private final AtomicInteger lookups = new AtomicInteger();

    private record Asked(Instant startAt, Instant endAt, int page, int lookupsSoFar) {
    }

    @BeforeEach
    void setUp() {
        seed = System.nanoTime();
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
        saysPageCount = true;
        beforeAnswer = call -> { };
        when(trakt.exchange(eq("the-code"), any()))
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
        assertThat(asked).allSatisfy(question -> assertThat(question.page()).isEqualTo(1));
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
        assertThat(asked).singleElement().satisfies(question -> {
            assertThat(question.startAt()).isEqualTo(NEWEST.minusSeconds(60));
            assertThat(question.endAt()).isNull();
        });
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
                throw new TraktException("Trakt answered reading history with 429", false);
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
                new TraktCursor.Older(null, NEWEST.minus(Duration.ofHours(4)).plusSeconds(1), 1));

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
        // Within that second, and only there, pages are counted.
        assertThat(asked).anySatisfy(question -> assertThat(question.page()).isGreaterThan(1));
        assertThat(asked).filteredOn(question -> question.page() > 1).allSatisfy(question ->
                assertThat(question.endAt()).isEqualTo(Instant.parse("2026-09-10T20:00:01Z")));
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
    }

    @Test
    @DisplayName("Trakt not saying how many pages there are does not end the history early")
    void noPageCount() {
        saysPageCount = false;
        LinkedStreamingAccount account = connect();
        twentyEpisodes();

        TraktSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(20);
        assertThat(recorded()).isEqualTo(refs(1, 20));
        assertThat(TraktCursor.parse(reload(account).getLastSyncCursor()).older()).isNull();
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
        assertThat(asked).hasSize(1);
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
                new TraktCursor.Older(null, NEWEST.minus(Duration.ofHours(3)).plusSeconds(1), 1));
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
        LinkedStreamingAccount waiting = reload(account);
        TraktCursor kept = TraktCursor.parse(waiting.getLastSyncCursor());
        waiting.setLastSyncCursor(new TraktCursor(kept.from(), kept.older(),
                new TraktCursor.Held(kept.held().title(), Instant.now().minus(Duration.ofHours(25)))).write());
        accounts.save(waiting);

        TraktSyncService.Result result = sync.sync(reload(account)).orElseThrow();

        assertThat(result.imported()).isEqualTo(3);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.problems()).containsExactly(series.getPrimaryTitle());
        assertThat(recorded()).isEqualTo(refs(1, 6));
        LinkedStreamingAccount after = reload(account);
        assertThat(after.getLastSyncError()).contains("could not be matched");
        TraktCursor cursor = TraktCursor.parse(after.getLastSyncCursor());
        assertThat(cursor.older()).isNull();
        // Still marked: the next viewing of that title does not hold the
        // history up for another day.
        assertThat(cursor.held()).isNotNull();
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
        int from = (page - 1) * pageSize;
        List<TraktResponses.HistoryItem> items = from >= stretch.size()
                ? List.of() : List.copyOf(stretch.subList(from, Math.min(stretch.size(), from + pageSize)));
        int pages = Math.max(1, (stretch.size() + pageSize - 1) / pageSize);
        return new TraktResponses.HistoryPage(items, page, saysPageCount ? pages : 0);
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
