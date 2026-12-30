package com.dhuelin.dev.watchguru.tracking;

import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.common.NotFoundException;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportWriter;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter;
import com.dhuelin.dev.watchguru.taste.TasteService;
import com.dhuelin.dev.watchguru.taste.TasteVerdict;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two writers meeting on a title that is not in the library yet (#499): each
 * finds no entry, and only one of them can make it. Many rounds, to meet in
 * more than one order.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class OneLibraryEntryTest {

    private static final int ROUNDS = 20;

    @Autowired private WatchlistService watchlist;
    @Autowired private TasteService taste;
    @Autowired private StreamingWatchWriter sync;
    @Autowired private ImportWriter file;
    @Autowired private StreamingServiceRepository services;
    @Autowired private AppUserRepository users;
    @Autowired private TitleRepository titles;
    @Autowired private SeasonRepository seasons;
    @Autowired private EpisodeRepository episodes;
    @Autowired private EpisodeWatchRepository episodeWatches;
    @Autowired private WatchlistItemRepository items;
    @Autowired private WatchEventRepository watchEvents;

    @Autowired private JdbcTemplate jdbc;

    private AppUser user;

    @FunctionalInterface
    private interface Step {
        void run() throws Exception;
    }

    @BeforeEach
    void setUp() {
        user = users.save(new AppUser("one-entry-" + TestIds.next() + "@example.com", "Viewer"));
    }

    /** A new series of three episodes, which nobody has in the library. */
    private List<Episode> series() {
        long id = TestIds.next();
        Season season = seasons.save(new Season(titles.save(new Title(id, TitleType.TV_SERIES, "New " + id)), 1));
        return List.of(episode(season, 1), episode(season, 2), episode(season, 3));
    }

    private Episode episode(Season season, int number) {
        Episode episode = new Episode(season, number);
        episode.setAirDate(LocalDate.now().minusDays(40 - number));
        return episodes.save(episode);
    }

    private MatchedRow row(String source, Episode episode) {
        Title title = episode.getTitle();
        return MatchedRow.matched(new ImportRow(source + ":" + episode.getId(), title.getPrimaryTitle(), null, null,
                        TitleType.TV_SERIES, 1, episode.getEpisodeNumber(), null, LocalDate.now().minusDays(3), null,
                        title.getTmdbId()),
                title.getId(), title.getPrimaryTitle(), episode.getId(), episode.code(), null);
    }

    private void synced(String service, Episode episode, Instant when) {
        assertThat(sync.write(user, row(service, episode), services.findBySlug(service).orElseThrow().getId(), when))
                .isNotEqualTo(StreamingWatchWriter.Outcome.NOT_PLACED);
    }

    /** Runs the steps at the same moment, and returns what any of them threw. */
    private static List<Throwable> together(Step... steps) {
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(steps.length)) {
            for (Step step : steps) {
                pool.submit(() -> {
                    try {
                        start.await();
                        step.run();
                    } catch (Throwable e) {
                        failures.add(e);
                    }
                });
            }
            start.countDown();
        }
        return failures;
    }

    private void hasWatched(int round, Episode of, int howMany) {
        Long title = of.getTitle().getId();
        assertThat(episodeWatches.countByUserIdAndTitleId(user.getId(), title)).as("round %d", round).isEqualTo(howMany);
        assertThat(items.findByUserIdAndTitleId(user.getId(), title)).as("round %d", round).isPresent();
    }

    @Test
    @Timeout(60)
    @DisplayName("a tap beside a sync of another episode: both are recorded")
    void tapBesideASync() {
        for (int round = 0; round < ROUNDS; round++) {
            List<Episode> all = series();
            assertThat(together(
                    () -> watchlist.logEpisodeWatched(user.getId(), all.get(0).getId(), Instant.now(), null),
                    () -> synced("trakt", all.get(1), Instant.now().minus(1, ChronoUnit.HOURS))))
                    .as("round %d", round).isEmpty();
            hasWatched(round, all.getFirst(), 2);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("two services syncing two episodes, beside a file with the third: all are recorded")
    void twoSyncsAndAFile() {
        for (int round = 0; round < ROUNDS; round++) {
            List<Episode> all = series();
            assertThat(together(
                    () -> synced("trakt", all.get(0), Instant.now().minus(3, ChronoUnit.HOURS)),
                    () -> synced("plex", all.get(1), Instant.now().minus(2, ChronoUnit.HOURS)),
                    () -> assertThat(file.write(user, row("tvtime", all.get(2)))).isTrue()))
                    .as("round %d", round).isEmpty();
            hasWatched(round, all.getFirst(), 3);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a tap and a sync of the same episode wait for each other instead of for ever")
    void tapAndSyncOfOneEpisode() {
        for (int round = 0; round < ROUNDS; round++) {
            Episode one = series().getFirst();
            assertThat(together(
                    () -> watchlist.logEpisodeWatched(user.getId(), one.getId(), Instant.now(), null),
                    () -> synced("trakt", one, Instant.now())))
                    .as("round %d", round).isEmpty();
            hasWatched(round, one, 1);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a series set to Watched beside a sync of one of its episodes: both go through, and it ends Watched")
    void setToWatchedBesideASync() {
        for (int round = 0; round < ROUNDS; round++) {
            List<Episode> all = series();
            Title title = all.getFirst().getTitle();
            Long entry = items.save(new WatchlistItem(user, title, WatchStatus.WATCHING)).getId();
            assertThat(together(
                    () -> watchlist.markWatched(user.getId(), entry),
                    () -> synced("plex", all.get(1), Instant.now().minus(1, ChronoUnit.HOURS))))
                    .as("round %d", round).isEmpty();
            hasWatched(round, all.getFirst(), 3);
            assertThat(watchEvents.findByUserIdAndEpisodeId(user.getId(), all.get(1).getId())).hasSize(1);
            assertThat(items.findById(entry).orElseThrow().getStatus()).isEqualTo(WatchStatus.COMPLETED);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a film added by hand beside a sync of its viewing: one entry, and neither fails")
    void addBesideASync() {
        for (int round = 0; round < ROUNDS; round++) {
            long id = TestIds.next();
            Title film = new Title(id, TitleType.MOVIE, "Film " + id);
            film.setDetailFetchedAt(Instant.now());
            Title saved = titles.save(film);
            MatchedRow viewing = MatchedRow.matched(new ImportRow("trakt:" + id, saved.getPrimaryTitle(), null, null,
                    TitleType.MOVIE, null, null, null, null, null, id), saved.getId(), saved.getPrimaryTitle(),
                    null, null, null);
            Long trakt = services.findBySlug("trakt").orElseThrow().getId();
            assertThat(together(
                    () -> watchlist.add(user.getId(), TitleType.MOVIE, id,
                            WatchStatus.WATCHLIST),
                    () -> sync.write(user, viewing, trakt, Instant.now())))
                    .as("round %d", round).isEmpty();
            assertThat(items.findByUserIdAndTitleId(user.getId(), saved.getId())).as("round %d", round).isPresent();
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("one swipe sent twice makes one entry, which taking the swipe back removes")
    void swipeSentTwice() {
        for (int round = 0; round < ROUNDS; round++) {
            Title film = film();
            Step swipe = () -> taste.swipe(user.getId(), TitleType.MOVIE, film.getTmdbId(), TasteVerdict.WANT,
                    List.of(), film.getPrimaryTitle(), false);
            assertThat(together(swipe, swipe)).as("round %d", round).isEmpty();
            taste.undo(user.getId(), TitleType.MOVIE, film.getTmdbId());
            assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).as("round %d", round).isEmpty();
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a rating and a note beside a mark and a file: nothing is lost (#500)")
    void changedBesideAMark() {
        for (int round = 0; round < ROUNDS; round++) {
            List<Episode> all = series();
            Long entry = items.save(new WatchlistItem(user, all.getFirst().getTitle(), WatchStatus.WATCHLIST)).getId();
            assertThat(together(
                    () -> watchlist.logEpisodeWatched(user.getId(), all.get(0).getId(), Instant.now(), null),
                    () -> watchlist.rate(user.getId(), entry, BigDecimal.TEN),
                    () -> assertThat(file.write(user, row("tvtime", all.get(1)))).isTrue(),
                    () -> watchlist.setNotes(user.getId(), entry, "Good")))
                    .as("round %d", round).isEmpty();
            hasWatched(round, all.getFirst(), 2);
            WatchlistItem after = items.findById(entry).orElseThrow();
            assertThat(after.getUserRating()).isEqualByComparingTo(BigDecimal.TEN);
            assertThat(after.getNotes()).isEqualTo("Good");
            assertThat(after.getStatus()).isEqualTo(WatchStatus.WATCHING);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a status set beside a rating and everything marked: nothing fails (#500)")
    void statusBesideARating() {
        for (int round = 0; round < ROUNDS; round++) {
            List<Episode> all = series();
            Title title = all.getFirst().getTitle();
            Long entry = items.save(new WatchlistItem(user, title, WatchStatus.WATCHLIST)).getId();
            assertThat(together(
                    () -> watchlist.updateStatus(user.getId(), entry, WatchStatus.ON_HOLD),
                    () -> watchlist.rate(user.getId(), entry, BigDecimal.TEN),
                    () -> watchlist.markSeriesWatched(user.getId(), title.getId())))
                    .as("round %d", round).isEmpty();
            WatchlistItem after = items.findById(entry).orElseThrow();
            assertThat(after.getUserRating()).isEqualByComparingTo(BigDecimal.TEN);
            assertThat(after.getStatus()).isIn(WatchStatus.ON_HOLD, WatchStatus.COMPLETED);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a film started while a watchlist sync takes it off stays, or was gone first: neither writes over the other")
    void startedBesideARemovalBySync() {
        for (int round = 0; round < ROUNDS; round++) {
            Title film = film();
            Long entry = items.save(new WatchlistItem(user, film, WatchStatus.WATCHLIST)).getId();
            List<Throwable> failures = together(
                    () -> watchlist.updateStatus(user.getId(), entry, WatchStatus.WATCHING),
                    () -> watchlist.removeFromSync(user.getId(), TitleType.MOVIE, film.getTmdbId()));
            if (items.findById(entry).isPresent()) {
                assertThat(failures).as("round %d", round).isEmpty();
                assertThat(items.findById(entry).orElseThrow().getStatus()).isEqualTo(WatchStatus.WATCHING);
            } else {
                assertThat(failures).as("round %d", round).singleElement().isInstanceOf(NotFoundException.class);
            }
        }
    }

    @Test
    @DisplayName("a wait for a lock has a limit (#500)")
    void waitsHaveALimit() {
        assertThat(jdbc.queryForObject("SHOW lock_timeout", String.class)).isEqualTo("20s");
    }

    private Title film() {
        long id = TestIds.next();
        Title film = new Title(id, TitleType.MOVIE, "Film " + id);
        film.setDetailFetchedAt(Instant.now());
        return titles.save(film);
    }
}
