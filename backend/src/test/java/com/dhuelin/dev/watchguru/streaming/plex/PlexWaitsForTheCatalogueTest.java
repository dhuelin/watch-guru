package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.provider.MetadataProvider;
import com.dhuelin.dev.watchguru.provider.MetadataProviderException;
import com.dhuelin.dev.watchguru.provider.model.ProviderSearchPage;
import com.dhuelin.dev.watchguru.streaming.domain.LinkStatus;
import com.dhuelin.dev.watchguru.streaming.domain.LinkedStreamingAccount;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * A viewing whose title the catalogue provider could not be asked about is
 * waited for, not passed over for good (#501). The server and the provider
 * are stand-ins; the server answers by date, oldest first, as Plex does.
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
class PlexWaitsForTheCatalogueTest {

    private static final long WATCHED = Instant.parse("2026-09-11T19:00:00Z").getEpochSecond();

    @MockitoBean private PlexClient plex;
    @MockitoBean private MetadataProvider provider;
    @Autowired private PlexConnectionService connections;
    @Autowired private PlexSyncService sync;
    @Autowired private AppUserRepository users;
    @Autowired private TitleRepository titles;
    @Autowired private WatchEventRepository watchEvents;
    @Autowired private LinkedStreamingAccountRepository accounts;
    @Autowired private CacheManager caches;

    private final List<PlexResponses.HistoryItem> onPlex = new ArrayList<>();
    private AppUser user;
    private Title known;
    private String missing;
    private boolean down;
    private boolean breaksOff;
    private String serverId;

    @BeforeEach
    void setUp() {
        long seed = TestIds.next();
        serverId = "server-1";
        user = users.save(new AppUser("plex-waits-" + seed + "@example.com", "Plex watcher"));
        known = film("Heat " + seed);
        missing = "Not Here Yet " + seed;

        when(plex.createPin()).thenReturn(new PlexResponses.Pin(seed, "pin-code", null));
        when(plex.checkPin(seed, "pin-code"))
                .thenReturn(Optional.of(new PlexResponses.Pin(seed, "pin-code", "plex-token")));
        when(plex.user("plex-token")).thenReturn(new PlexResponses.User(42L, "watcher", "Watcher"));
        when(plex.resources("plex-token")).thenAnswer(call -> List.of(
                new PlexResponses.Resource("Living room", "server", serverId, true, "server-token",
                        List.of(new PlexResponses.Connection("https://1-2-3-4.abc.plex.direct:32400", false, false))),
                // Never to be reached from here, as a server without remote access.
                new PlexResponses.Resource("Old NAS", "server", "server-2", true, "server-token", List.of())));
        when(plex.history(any(), any(), any(), anyInt())).thenAnswer(call -> {
            Long after = call.getArgument(2);
            int start = call.getArgument(3);
            if (breaksOff && start > 0) {
                throw new PlexException("The server broke off", false);
            }
            List<PlexResponses.HistoryItem> items = onPlex.stream()
                    .filter(item -> after == null || item.viewedAt() > after).skip(start).limit(100).toList();
            return new PlexResponses.HistoryContainer(items.size(), items.size(), items);
        });
        when(provider.search(anyString(), anyInt(), any())).thenAnswer(call -> {
            if (down) {
                throw new MetadataProviderException("TMDB does not answer", null, true);
            }
            return new ProviderSearchPage(List.of(), 1, 0, 0);
        });
    }

    private Title film(String name) {
        Title film = new Title(TestIds.next(), TitleType.MOVIE, name);
        film.setReleaseDate(LocalDate.of(1995, 12, 15));
        return titles.save(film);
    }

    private void watched(String id, String name, long at) {
        onPlex.add(new PlexResponses.HistoryItem(id, id, "movie", name, null, null, null, 1995, null, at, 1L));
    }

    private LinkedStreamingAccount connect() {
        PlexConnectionService.Authorization flow = connections.authorize(user, null);
        return connections.complete(user, flow.state(), flow.pinId(), "pin-code").orElseThrow();
    }

    private LinkedStreamingAccount reload(LinkedStreamingAccount account) {
        return accounts.findWithUserAndServiceById(account.getId()).orElseThrow();
    }

    private int viewings() {
        return watchEvents.findByUserIdOrderByWatchedAtDesc(user.getId(), PageRequest.of(0, 50)).getContent().size();
    }

    /** When the wait at the first server began. */
    private long clockOf(LinkedStreamingAccount account) {
        Matcher clock = Pattern.compile("\"~server-1@\\d+\":(\\d+)").matcher(reload(account).getLastSyncCursor());
        assertThat(clock.find()).as("a clock in the cursor").isTrue();
        return Long.parseLong(clock.group(1));
    }

    /** The provider's answers are kept for a minute; here, days pass between two syncs. */
    private void forgetAnswers() {
        caches.getCacheNames().forEach(name -> caches.getCache(name).clear());
    }

    /** As if the sync had started to wait this long ago. */
    private void waitedFor(LinkedStreamingAccount account, Duration waited) {
        LinkedStreamingAccount current = reload(account);
        long since = Instant.now().minus(waited).getEpochSecond();
        assertThat(current.getLastSyncCursor()).contains("\"~");
        current.setLastSyncCursor(current.getLastSyncCursor().replaceAll("(\"~server-1@\\d+\"):\\d+", "$1:" + since));
        accounts.save(current);
    }

    @Test
    @DisplayName("the sync stops at the title, says so, and records it with what is newer once the provider answers")
    void waitsAndCarriesOn() {
        watched("1", known.getPrimaryTitle(), WATCHED);
        watched("2", missing, WATCHED + 7_200);
        watched("3", known.getPrimaryTitle(), WATCHED + 90_000);
        LinkedStreamingAccount account = connect();
        down = true;

        PlexSyncService.Result first = sync.sync(account).orElseThrow();

        assertThat(first.imported()).isEqualTo(1);
        assertThat(first.failed()).isZero();
        LinkedStreamingAccount waiting = reload(account);
        assertThat(waiting.getStatus()).isEqualTo(LinkStatus.CONNECTED);
        assertThat(waiting.getLastSyncError()).contains(missing).contains("carries on from there");
        assertThat(waiting.getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 7_200)).contains("\"~");

        // Still down: nothing moves, and nothing is lost.
        assertThat(sync.sync(waiting).orElseThrow().imported()).isZero();

        down = false;
        film(missing);
        PlexSyncService.Result last = sync.sync(waiting).orElseThrow();

        assertThat(last.imported()).isEqualTo(2);
        assertThat(viewings()).isEqualTo(3);
        LinkedStreamingAccount done = reload(account);
        assertThat(done.getLastSyncError()).doesNotContain(missing);
        assertThat(done.getLastSyncCursor()).isEqualTo("{\"server-1\":" + (WATCHED + 90_000) + "}");
    }

    @Test
    @DisplayName("after a day it is given up as not matched, and the rest is read")
    void givesUpAfterADay() {
        watched("1", missing, WATCHED);
        watched("2", known.getPrimaryTitle(), WATCHED + 7_200);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        waitedFor(account, Duration.ofHours(23));
        assertThat(sync.sync(account).orElseThrow().imported()).isZero();

        waitedFor(account, Duration.ofHours(25));
        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(1);
        assertThat(result.problems()).containsExactly(missing);

        assertThat(reload(account).getLastSyncCursor()).doesNotContain("~");
    }

    @Test
    @DisplayName("once a title was waited for and found, the next one gets a day of its own")
    void eachPlaceItsOwnDay() {
        watched("1", missing, WATCHED);
        watched("2", missing + " Either", WATCHED + 7_200);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        waitedFor(account, Duration.ofHours(25));
        film(missing);

        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.imported()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 7_200)).contains("\"~");
    }

    @Test
    @DisplayName("a series the provider always fails on holds the history up once, not once an episode")
    void aSeriesOnce() {
        for (int number = 1; number <= 3; number++) {
            onPlex.add(new PlexResponses.HistoryItem("e" + number, "e" + number, "episode", "Episode " + number,
                    missing, 1, number, 2022, null, WATCHED + number * 3_600L, 1L));
        }
        watched("9", known.getPrimaryTitle(), WATCHED + 90_000);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        waitedFor(account, Duration.ofHours(25));

        PlexSyncService.Result result = sync.sync(account).orElseThrow();

        assertThat(result.failed()).isEqualTo(3);
        assertThat(result.imported()).isEqualTo(1);
    }

    @Test
    @DisplayName("given up as the newest viewing, it is not waited for again, and the next title still is")
    void givenUpOnce() {
        watched("1", missing, WATCHED);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        waitedFor(account, Duration.ofHours(25));
        assertThat(sync.sync(account).orElseThrow().failed()).isEqualTo(1);

        watched("2", known.getPrimaryTitle(), WATCHED + 7_200);
        watched("3", missing + " Either", WATCHED + 90_000);
        PlexSyncService.Result next = sync.sync(account).orElseThrow();

        assertThat(next.imported()).isEqualTo(1);
        assertThat(reload(account).getLastSyncError()).contains(missing + " Either");
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 90_000))
                .contains("\"~server-1@" + (WATCHED + 90_000) + "\"").doesNotContain("@" + WATCHED + "\"");
    }

    @Test
    @DisplayName("a wait the provider ended leaves no old clock for the next outage")
    void nextOutageHasItsOwnDay() {
        watched("1", missing, WATCHED);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        waitedFor(account, Duration.ofHours(48));
        down = false;
        forgetAnswers();
        assertThat(sync.sync(account).orElseThrow().failed()).isEqualTo(1);

        watched("2", missing + " Either", WATCHED + 7_200);
        watched("3", known.getPrimaryTitle(), WATCHED + 90_000);
        down = true;
        forgetAnswers();
        assertThat(sync.sync(account).orElseThrow().imported()).isZero();

        assertThat(reload(account).getLastSyncError()).contains(missing + " Either").contains("carries on from there");
        assertThat(reload(account).getLastSyncCursor()).contains("\"server-1\":" + (WATCHED + 7_200));
    }

    @Test
    @DisplayName("a server that answers with nothing for once does not end the wait")
    void emptyAnswer() {
        watched("1", missing, WATCHED);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        List<PlexResponses.HistoryItem> history = List.copyOf(onPlex);
        onPlex.clear();
        sync.sync(account);
        onPlex.addAll(history);

        assertThat(sync.sync(account).orElseThrow().failed()).isZero();
        assertThat(reload(account).getLastSyncError()).contains(missing).contains("carries on from there");
    }

    @Test
    @DisplayName("a known title in the same second does not start the wait again")
    void sameSecond() {
        watched("1", known.getPrimaryTitle(), WATCHED);
        watched("2", missing, WATCHED);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        waitedFor(account, Duration.ofHours(23));
        sync.sync(account);
        assertThat(reload(account).getLastSyncError()).contains("carries on from there");
        assertThat(clockOf(account)).isLessThan(Instant.now().minus(Duration.ofHours(22)).getEpochSecond());

        waitedFor(account, Duration.ofHours(25));
        assertThat(sync.sync(account).orElseThrow().problems()).containsExactly(missing);
    }

    @Test
    @DisplayName("a server that breaks off after a title was given up does not start the wait again")
    void breaksOffAfterGivingUp() {
        for (int number = 0; number < 100; number++) {
            boolean known = number % 99 != 0;
            watched("m" + number, known ? this.known.getPrimaryTitle() : missing + " " + number, WATCHED + number);
        }
        watched("9", film("Ronin " + TestIds.next()).getPrimaryTitle(), WATCHED + 90_000);
        LinkedStreamingAccount account = connect();
        down = true;
        sync.sync(account);
        waitedFor(account, Duration.ofHours(25));

        breaksOff = true;
        sync.sync(account);
        assertThat(clockOf(account)).isPositive();
        breaksOff = false;

        assertThat(sync.sync(account).orElseThrow().imported()).isEqualTo(1);
    }

    @Test
    @DisplayName("a clock is not carried over to another place in the history, however the run in between ended")
    void clockStaysWithItsPlace() {
        watched("1", missing, WATCHED);
        LinkedStreamingAccount account = connect();
        LinkedStreamingAccount current = reload(account);
        long old = Instant.now().minus(Duration.ofDays(3)).getEpochSecond();
        current.setLastSyncCursor("{\"server-1\":" + WATCHED + ",\"~server-1@" + (WATCHED - 100) + "\":" + old + "}");
        accounts.save(current);
        down = true;

        assertThat(sync.sync(account).orElseThrow().failed()).isZero();
        assertThat(reload(account).getLastSyncError()).contains(missing);
    }

    @Test
    @DisplayName("a full sync does not stop at what an earlier one got past")
    void fullSyncReadsOn() {
        watched("1", missing, WATCHED);
        watched("2", known.getPrimaryTitle(), WATCHED + 7_200);
        LinkedStreamingAccount account = connect();
        assertThat(sync.sync(account).orElseThrow().imported()).isEqualTo(1);
        watched("3", known.getPrimaryTitle(), WATCHED + 180_000);
        down = true;

        PlexSyncService.Result full = sync.sync(account, true).orElseThrow();

        assertThat(full.failed()).isEqualTo(1);
        assertThat(reload(account).getLastSyncCursor()).isEqualTo("{\"server-1\":" + (WATCHED + 180_000) + "}");
    }

    @Test
    @DisplayName("many servers and a wait fit in the cursor")
    void longCursor() {
        serverId = "s".repeat(250);
        watched("1", missing, WATCHED);
        watched("2", known.getPrimaryTitle(), WATCHED + 7_200);
        LinkedStreamingAccount account = connect();
        down = true;

        assertThat(sync.sync(account).orElseThrow().imported()).isZero();
        assertThat(reload(account).getLastSyncCursor()).contains(serverId).contains("\"~");
    }
}
