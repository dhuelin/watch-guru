package com.dhuelin.dev.watchguru.tracking;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.UpNextService;
import com.dhuelin.dev.watchguru.tracking.service.UpNextService.UpNext;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The loop a tracker is for: watch, catch up, and be told what is next when
 * the series comes back (#401), from the first episode somebody marks (#407),
 * with a film that stays Watched when a duplicate viewing is deleted (#411).
 *
 * <p>Watched means "finished everything aired". These tests are about the
 * day that stops being everything.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class ReturningSeriesTest {

    @Autowired private WatchlistService watchlist;
    @Autowired private UpNextService upNext;
    @Autowired private ApiMapper mapper;
    @Autowired private AppUserRepository users;
    @Autowired private TitleRepository titles;
    @Autowired private SeasonRepository seasons;
    @Autowired private EpisodeRepository episodes;
    @Autowired private WatchEventRepository watchEvents;
    @Autowired private EpisodeWatchRepository episodeWatches;
    @Autowired private WatchlistItemRepository items;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagers;
    @Autowired private PlatformTransactionManager transactions;

    private AppUser user;

    @BeforeEach
    void setUp() {
        user = users.save(new AppUser("returning-" + System.nanoTime() + "@example.com", "Viewer"));
    }

    private Title series(String name) {
        return titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, name));
    }

    private Episode episode(Title series, int seasonNumber, int number, LocalDate airDate) {
        Season season = seasons.findByTitleIdAndSeasonNumber(series.getId(), seasonNumber)
                .orElseGet(() -> seasons.save(new Season(series, seasonNumber)));
        Episode episode = new Episode(season, number);
        episode.setAirDate(airDate);
        episode.setRuntimeMinutes(45);
        return episodes.save(episode);
    }

    private void inLibrary(Title title, WatchStatus status) {
        items.save(new WatchlistItem(user, title, status));
    }

    private WatchlistItem item(Title title) {
        return items.findByUserIdAndTitleId(user.getId(), title.getId()).orElseThrow();
    }

    /** Moves the day a series was finished (or added) into the past, as time would. */
    private void finishedDaysAgo(Title title, int days) {
        finishedAt(title, Instant.now().minus(days, ChronoUnit.DAYS));
    }

    private void finishedAt(Title title, Instant when) {
        Timestamp then = Timestamp.from(when);
        jdbc.update("update watchlist_item set completed_at = ?, added_at = ? where user_id = ? and title_id = ?",
                then, then, user.getId(), title.getId());
    }

    private List<UpNext> upNext() {
        return upNext.forUser(user.getId(), 50);
    }

    private LocalDate daysAgo(int days) {
        return LocalDate.now().minusDays(days);
    }

    // --- a series that comes back (#401) ------------------------------------

    @Test
    @DisplayName("a caught-up series returns to Up Next when its next episode airs, and leaves when that is watched")
    void caughtUpSeriesReturns() {
        Title show = series("Weekly");
        Episode first = episode(show, 1, 1, daysAgo(30));
        Episode second = episode(show, 1, 2, daysAgo(23));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null);
        watchlist.logEpisodeWatched(user.getId(), second.getId(), Instant.now(), null);

        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.COMPLETED);
        assertThat(upNext()).isEmpty();

        finishedDaysAgo(show, 10);
        Episode third = episode(show, 1, 3, daysAgo(1));
        episode(show, 1, 4, LocalDate.now().plusDays(6));

        List<UpNext> now = upNext();
        assertThat(now).hasSize(1);
        assertThat(now.getFirst().title().getId()).isEqualTo(show.getId());
        assertThat(now.getFirst().nextEpisode().getId()).isEqualTo(third.getId());
        assertThat(now.getFirst().watchedEpisodes()).isEqualTo(2);
        assertThat(now.getFirst().airedEpisodes()).isEqualTo(3);
        // Read, not written: it is still under Watched until they act on it.
        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.COMPLETED);

        watchlist.logEpisodeWatched(user.getId(), third.getId(), Instant.now(), null);

        assertThat(upNext()).isEmpty();
        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.COMPLETED);
    }

    @Test
    @DisplayName("with two new episodes, the first is next and watching it leaves the series Watching")
    void newSeasonIsWatchedInOrder() {
        Title show = series("New season");
        Episode old = episode(show, 1, 1, daysAgo(400));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), old.getId(), Instant.now().minus(390, ChronoUnit.DAYS), null);
        finishedDaysAgo(show, 390);
        Episode newFirst = episode(show, 2, 1, daysAgo(8));
        Episode newSecond = episode(show, 2, 2, daysAgo(1));

        assertThat(upNext()).singleElement()
                .satisfies(entry -> {
                    assertThat(entry.nextEpisode().getId()).isEqualTo(newFirst.getId());
                    assertThat(entry.following()).extracting(Episode::getId).containsExactly(newSecond.getId());
                });

        watchlist.logEpisodeWatched(user.getId(), newFirst.getId(), Instant.now(), null);

        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.WATCHING);
        assertThat(upNext()).singleElement()
                .satisfies(entry -> assertThat(entry.nextEpisode().getId()).isEqualTo(newSecond.getId()));
    }

    @Test
    @DisplayName("each entry says when its episode aired, so an app can mark a new one (#482)")
    void saysWhenItAired() {
        Title show = series("Weekly");
        Episode episode = episode(show, 1, 1, daysAgo(2));
        inLibrary(show, WatchStatus.WATCHING);

        assertThat(mapper.toUpNext(upNext().getFirst()).nextEpisodeAirDate()).isEqualTo(episode.getAirDate());
    }

    @Test
    @DisplayName("each entry says what follows once its episode is watched, as far as it has aired (#440)")
    void saysWhatFollows() {
        Title show = series("Binge");
        episode(show, 0, 1, daysAgo(90));
        List<Episode> all = new ArrayList<>();
        for (int number = 1; number <= 6; number++) {
            all.add(episode(show, 1, number, daysAgo(60 - number)));
        }
        episode(show, 1, 7, LocalDate.now().plusDays(6));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), all.get(0).getId(), Instant.now(), null);
        // Already watched, so not something that follows.
        watchlist.logEpisodeWatched(user.getId(), all.get(3).getId(),
                Instant.now().minus(5, ChronoUnit.DAYS), null);

        // Three watched one after another, each time from the front of what
        // the first answer said.
        UpNext first = upNext().getFirst();
        assertThat(first.nextEpisode().getId()).isEqualTo(all.get(1).getId());
        assertThat(first.following()).extracting(Episode::getId)
                .containsExactly(all.get(2).getId(), all.get(4).getId(), all.get(5).getId());

        watchlist.logEpisodeWatched(user.getId(), all.get(1).getId(), Instant.now(), null);
        assertThat(upNext().getFirst().nextEpisode().getId()).isEqualTo(first.following().getFirst().getId());

        watchlist.logEpisodeWatched(user.getId(), all.get(2).getId(), Instant.now(), null);
        watchlist.logEpisodeWatched(user.getId(), all.get(4).getId(), Instant.now(), null);
        assertThat(upNext()).singleElement().satisfies(entry -> {
            assertThat(entry.nextEpisode().getId()).isEqualTo(all.get(5).getId());
            assertThat(entry.following()).isEmpty();
        });
    }

    @Test
    @DisplayName("each entry names its library entry, and one on hold or dropped is not listed (#458)")
    void leavesWithItsStatus() {
        Title going = series("Going");
        Episode seen = episode(going, 1, 1, daysAgo(20));
        episode(going, 1, 2, daysAgo(10));
        inLibrary(going, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), seen.getId(), Instant.now(), null);
        cameBack("Back");
        assertThat(item(going).getStatus()).isEqualTo(WatchStatus.WATCHING);

        List<UpNext> both = upNext();
        assertThat(both).hasSize(2).allSatisfy(entry ->
                assertThat(entry.libraryItemId()).isEqualTo(item(entry.title()).getId()));

        watchlist.updateStatus(user.getId(), both.get(0).libraryItemId(), WatchStatus.ON_HOLD);
        watchlist.updateStatus(user.getId(), both.get(1).libraryItemId(), WatchStatus.DROPPED);
        assertThat(upNext()).isEmpty();

        // What Undo sends, for either: the same episode is next again, and
        // none has been ticked along the way.
        for (UpNext entry : both) {
            watchlist.updateStatus(user.getId(), entry.libraryItemId(), WatchStatus.WATCHING);
        }
        assertThat(upNext()).extracting(entry -> entry.nextEpisode().getId()).containsExactlyInAnyOrder(
                both.get(0).nextEpisode().getId(), both.get(1).nextEpisode().getId());
    }

    @Test
    @DisplayName("ten more series cost no more queries (#450)")
    void queriesDoNotGrowWithTheLibrary() {
        watchedOneOfTwo("Watching 0", 2);
        cameBack("Back 0");
        long few = queries(() -> assertThat(upNext()).hasSize(2));

        for (int i = 1; i <= 5; i++) {
            watchedOneOfTwo("Watching " + i, 10 + i);
            cameBack("Back " + i);
        }
        assertThat(queries(() -> assertThat(upNext()).hasSize(12))).isEqualTo(few);
        assertThat(upNext.forUser(user.getId(), 3)).hasSize(3);
    }

    @Test
    @DisplayName("series watched without a date are listed, last of all")
    void undatedWatches() {
        Title seen = series("Set to Watched");
        episode(seen, 1, 1, daysAgo(300));
        inLibrary(seen, WatchStatus.WATCHING);
        watchlist.markSeriesWatched(user.getId(), seen.getId());
        assertThat(jdbc.queryForObject("select count(watched_at) from episode_watch where user_id = ?",
                Integer.class, user.getId())).isZero();
        finishedDaysAgo(seen, 200);
        Episode back = episode(seen, 2, 1, daysAgo(3));
        assertThat(upNext()).extracting(entry -> entry.nextEpisode().getId()).containsExactly(back.getId());

        for (int i = 0; i < 2; i++) {
            watchedOneOfTwo("Undated " + i, 1);
        }
        jdbc.update("update episode_watch set watched_at = null where user_id = ?", user.getId());
        watchedOneOfTwo("Dated", 1);
        assertThat(upNext()).extracting(entry -> entry.title().getPrimaryTitle())
                .hasSize(4).startsWith("Dated", "Set to Watched");
    }

    private void watchedOneOfTwo(String name, int daysAgo) {
        Title show = series(name);
        Episode first = episode(show, 1, 1, daysAgo(60));
        episode(show, 1, 2, daysAgo(59));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now().minus(daysAgo, ChronoUnit.DAYS), null);
    }

    private void cameBack(String name) {
        Title show = series(name);
        Episode first = episode(show, 1, 1, daysAgo(300));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now().minus(290, ChronoUnit.DAYS), null);
        finishedDaysAgo(show, 290);
        episode(show, 2, 1, daysAgo(3));
        episode(show, 2, 2, daysAgo(2));
    }

    /** How many statements {@code read} sends to the database. */
    private long queries(Runnable read) {
        Statistics statistics = entityManagers.unwrap(SessionFactory.class).getStatistics();
        boolean before = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long start = statistics.getPrepareStatementCount();
            read.run();
            return statistics.getPrepareStatementCount() - start;
        } finally {
            statistics.setStatisticsEnabled(before);
        }
    }

    @Test
    @DisplayName("a returned series ranks by the day its episode aired, above one last watched before that")
    void returnedSeriesRanksByAirDate() {
        Title binge = series("Binge");
        Episode bingeFirst = episode(binge, 1, 1, daysAgo(60));
        episode(binge, 1, 2, daysAgo(59));
        inLibrary(binge, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), bingeFirst.getId(), Instant.now().minus(5, ChronoUnit.DAYS), null);

        Title back = series("Back");
        Episode backFirst = episode(back, 1, 1, daysAgo(300));
        inLibrary(back, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), backFirst.getId(), Instant.now().minus(290, ChronoUnit.DAYS), null);
        finishedDaysAgo(back, 290);
        episode(back, 2, 1, daysAgo(2));

        assertThat(upNext()).extracting(entry -> entry.title().getId())
                .containsExactly(back.getId(), binge.getId());
    }

    @Test
    @DisplayName("the line is the UTC day it was finished: an episode of that day stays out, the next day's returns")
    void finishedDayIsTheLine() {
        LocalDate yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1);
        for (String time : List.of("T00:00:01Z", "T23:59:59Z")) {
            Title show = series("Boundary " + time);
            Episode first = episode(show, 1, 1, yesterday.minusDays(7));
            inLibrary(show, WatchStatus.WATCHING);
            watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null);
            finishedAt(show, Instant.parse(yesterday + time));

            // Aired the day it was finished: part of what Watched covered.
            episode(show, 1, 2, yesterday);
            assertThat(upNext()).as("finished %s, aired that day", time).isEmpty();

            Episode nextDay = episode(show, 1, 3, yesterday.plusDays(1));
            assertThat(upNext()).as("finished %s, aired the day after", time).singleElement()
                    .satisfies(entry -> assertThat(entry.nextEpisode().getId()).isEqualTo(nextDay.getId()));

            watchlist.updateStatus(user.getId(), item(show).getId(), WatchStatus.DROPPED);
        }
    }

    @Test
    @DisplayName("without a finished date, the day it was added is the line")
    void addedDayStandsInForFinished() {
        Title show = series("Added as Watched");
        Episode first = episode(show, 1, 1, daysAgo(30));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null);
        jdbc.update("update watchlist_item set completed_at = null, added_at = ? where user_id = ? and title_id = ?",
                Timestamp.from(Instant.now().minus(10, ChronoUnit.DAYS)), user.getId(), show.getId());
        episode(show, 1, 2, daysAgo(12));
        Episode since = episode(show, 1, 3, daysAgo(3));

        assertThat(upNext()).singleElement()
                .satisfies(entry -> assertThat(entry.nextEpisode().getId()).isEqualTo(since.getId()));
    }

    @Test
    @DisplayName("a series added straight as Watched, with nothing ticked, stays where it was put")
    void seenSeriesWithNoTicksStaysOut() {
        Title seen = series("Seen years ago");
        episode(seen, 1, 1, daysAgo(900));
        episode(seen, 1, 2, daysAgo(893));
        inLibrary(seen, WatchStatus.COMPLETED);

        // Not its first episode: they said they have seen it.
        assertThat(upNext()).isEmpty();

        // Nor a revival: a swipe is not following a series. Coming up has it.
        finishedDaysAgo(seen, 5);
        Episode revival = episode(seen, 2, 1, daysAgo(1));

        assertThat(upNext()).isEmpty();

        // Until they pick it up: then it is a series like any other.
        watchlist.logEpisodeWatched(user.getId(), revival.getId(), Instant.now(), null);
        episode(seen, 2, 2, LocalDate.now());

        assertThat(item(seen).getStatus()).isEqualTo(WatchStatus.WATCHING);
        assertThat(upNext()).hasSize(1);
    }

    @Test
    @DisplayName("a new special, or an episode that has not aired, brings nothing back")
    void specialsAndUnairedBringNothingBack() {
        Title show = series("Specials");
        Episode only = episode(show, 1, 1, daysAgo(40));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), only.getId(), Instant.now(), null);
        finishedDaysAgo(show, 20);
        episode(show, 0, 1, daysAgo(2));
        episode(show, 2, 1, LocalDate.now().plusDays(3));

        assertThat(upNext()).isEmpty();
    }

    @Test
    @DisplayName("a series on hold or dropped stays out, whatever has aired")
    void onHoldAndDroppedStayOut() {
        Title paused = series("Paused");
        episode(paused, 1, 1, daysAgo(40));
        inLibrary(paused, WatchStatus.ON_HOLD);
        Title dropped = series("Dropped");
        episode(dropped, 1, 1, daysAgo(40));
        inLibrary(dropped, WatchStatus.DROPPED);
        finishedDaysAgo(paused, 60);
        finishedDaysAgo(dropped, 60);

        assertThat(upNext()).isEmpty();
    }

    // --- specials and the status (#401) -------------------------------------

    @Test
    @DisplayName("the last episode of the main run finishes a series although a special is unwatched")
    void unwatchedSpecialDoesNotHoldBackWatched() {
        Title show = series("With special");
        Episode first = episode(show, 1, 1, daysAgo(30));
        Episode second = episode(show, 1, 2, daysAgo(23));
        episode(show, 0, 1, daysAgo(25));
        inLibrary(show, WatchStatus.WATCHING);

        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null);
        watchlist.logEpisodeWatched(user.getId(), second.getId(), Instant.now(), null);

        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.COMPLETED);
    }

    @Test
    @DisplayName("a watched special does not finish a series one episode early")
    void watchedSpecialDoesNotFinishEarly() {
        Title show = series("Special first");
        Episode first = episode(show, 1, 1, daysAgo(30));
        episode(show, 1, 2, daysAgo(23));
        Episode special = episode(show, 0, 1, daysAgo(25));
        inLibrary(show, WatchStatus.WATCHING);

        watchlist.logEpisodeWatched(user.getId(), special.getId(), Instant.now(), null);
        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null);

        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.WATCHING);
        assertThat(upNext()).hasSize(1);
    }

    @Test
    @DisplayName("rewatching an episode of a finished series does not move the day it was finished")
    void rewatchKeepsFinishedDay() {
        Title show = series("Rewatched");
        Episode only = episode(show, 1, 1, daysAgo(60));
        inLibrary(show, WatchStatus.WATCHING);
        watchlist.logEpisodeWatched(user.getId(), only.getId(), Instant.now(), null);
        finishedDaysAgo(show, 30);
        Instant finished = item(show).getCompletedAt();

        watchlist.logEpisodeWatched(user.getId(), only.getId(), Instant.now(), null);

        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.COMPLETED);
        assertThat(item(show).getCompletedAt()).isEqualTo(finished);
    }

    // --- the first mark adds the title (#407) --------------------------------

    @Test
    @DisplayName("marking an episode of a series that is not in the library adds it as Watching")
    void firstEpisodeMarkAddsSeries() {
        Title found = series("Found in Search");
        Episode first = episode(found, 1, 1, daysAgo(30));
        Episode second = episode(found, 1, 2, daysAgo(23));

        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null, "ref-" + System.nanoTime());

        WatchlistItem added = item(found);
        assertThat(added.getStatus()).isEqualTo(WatchStatus.WATCHING);
        assertThat(added.getStartedAt()).isNotNull();
        assertThat(upNext()).singleElement()
                .satisfies(entry -> assertThat(entry.nextEpisode().getId()).isEqualTo(second.getId()));
    }

    @Test
    @DisplayName("marking all up to the last episode of an unlisted series adds it as Watched")
    void bulkMarkAddsSeries() {
        Title found = series("Marked in one go");
        episode(found, 1, 1, daysAgo(30));
        Episode last = episode(found, 1, 2, daysAgo(23));

        watchlist.markWatchedUpTo(user.getId(), last.getId(), null);

        assertThat(item(found).getStatus()).isEqualTo(WatchStatus.COMPLETED);
        assertThat(item(found).getCompletedAt()).isNotNull();
    }

    @Test
    @DisplayName("a mark with nothing to mark neither adds a series nor starts one")
    void emptyBulkMarkChangesNothing() {
        Title found = series("Only looked at");
        episode(found, 1, 1, daysAgo(30));
        Episode special = episode(found, 0, 1, daysAgo(20));

        // "Up to here" leaves specials out, so on a special it marks nothing.
        watchlist.markWatchedUpTo(user.getId(), special.getId(), null);
        watchlist.markSeasonWatched(user.getId(), found.getId(), 7, null);

        assertThat(items.findByUserIdAndTitleId(user.getId(), found.getId())).isEmpty();
        assertThat(upNext()).isEmpty();

        inLibrary(found, WatchStatus.WATCHLIST);
        watchlist.markWatchedUpTo(user.getId(), special.getId(), null);

        assertThat(item(found).getStatus()).isEqualTo(WatchStatus.WATCHLIST);
    }

    @Test
    @Timeout(60)
    @DisplayName("first marks of one series arriving together make one entry and lose no viewing")
    void parallelFirstMarks() throws Exception {
        Title found = series("Two devices");
        List<Episode> all = new ArrayList<>();
        for (int number = 1; number <= 6; number++) {
            all.add(episode(found, 1, number, daysAgo(40 - number)));
        }

        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(all.size())) {
            for (Episode one : all) {
                pool.submit(() -> {
                    try {
                        start.await();
                        watchlist.logEpisodeWatched(user.getId(), one.getId(), Instant.now(), null);
                    } catch (Throwable e) {
                        failures.add(e);
                    }
                });
            }
            start.countDown();
        }

        assertThat(failures).isEmpty();
        assertThat(episodeWatches.countByUserIdAndTitleId(user.getId(), found.getId())).isEqualTo(6);
        assertThat(item(found).getStatus()).isEqualTo(WatchStatus.COMPLETED);
    }

    // --- one at a time per entry (#495) -------------------------------------

    @FunctionalInterface
    private interface Step {
        void run() throws Exception;
    }

    /** Runs the steps at the same moment, and returns what any of them threw. */
    private List<Throwable> together(List<Step> steps) {
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(steps.size())) {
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

    /**
     * Waits until this many transactions of this database are waiting for a
     * lock. From {@code pg_locks}, which is live; {@code pg_stat_activity} is
     * not when asked inside a transaction, where its first answer is kept.
     */
    private void awaitWaiting(int howMany) {
        long giveUp = System.currentTimeMillis() + 15_000;
        while (true) {
            Integer waiting = jdbc.queryForObject("select count(*) from pg_locks l join pg_database d on d.oid = "
                    + "(select database from pg_locks h where h.pid = l.pid and h.locktype = 'relation' limit 1) "
                    + "where not l.granted and d.datname = current_database()", Integer.class);
            if (waiting != null && waiting >= howMany) {
                return;
            }
            assertThat(System.currentTimeMillis()).as("%d waiting for the entry's lock", howMany).isLessThan(giveUp);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("the two marks that finish a series take their turn, and it ends Watched")
    void lastTwoMarksTakeTheirTurn() throws Exception {
        // The half of #495 that fails without a word. Each mark counts the
        // watched episodes without the other's until that one commits, so
        // unless they take their turn both see one missing and the series
        // stays Watching. The entry's lock is held here until both are under
        // way: with it both wait and the second counts after the first; if
        // they did not ask for it, nobody would be waiting.
        Title found = series("Last two together");
        List<Episode> all = new ArrayList<>();
        for (int number = 1; number <= 6; number++) {
            all.add(episode(found, 1, number, daysAgo(40 - number)));
        }
        inLibrary(found, WatchStatus.WATCHING);
        for (Episode seen : all.subList(0, 4)) {
            watchlist.logEpisodeWatched(user.getId(), seen.getId(), Instant.now(), null);
        }
        Long entryId = item(found).getId();

        List<Future<?>> marks = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                assertThat(items.lockAndRefresh(items.findById(entryId).orElseThrow())).isTrue();
                for (Episode last : all.subList(4, 6)) {
                    marks.add(pool.submit(
                            () -> watchlist.logEpisodeWatched(user.getId(), last.getId(), Instant.now(), null)));
                }
                awaitWaiting(2);
            });
            for (Future<?> mark : marks) {
                mark.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(episodeWatches.countByUserIdAndTitleId(user.getId(), found.getId())).isEqualTo(6);
        assertThat(item(found).getStatus()).isEqualTo(WatchStatus.COMPLETED);
    }

    @Test
    @Timeout(60)
    @DisplayName("marks of one series arriving together all go through, and it ends Watched")
    void parallelLastMarks() {
        // All six write the entry (the first of them starts it, the last
        // finishes it). Unless they take their turn they meet on its version
        // and some fail. Many rounds, to meet in more than one order.
        for (int round = 0; round < 25; round++) {
            Title found = series("Finished together " + round);
            List<Step> marks = new ArrayList<>();
            for (int number = 1; number <= 6; number++) {
                Episode one = episode(found, 1, number, daysAgo(40 - number));
                marks.add(() -> watchlist.logEpisodeWatched(user.getId(), one.getId(), Instant.now(), null));
            }
            inLibrary(found, WatchStatus.WATCHING);

            assertThat(together(marks)).as("round %d", round).isEmpty();

            assertThat(episodeWatches.countByUserIdAndTitleId(user.getId(), found.getId()))
                    .as("round %d", round).isEqualTo(6);
            WatchlistItem entry = item(found);
            assertThat(entry.getStatus()).as("round %d", round).isEqualTo(WatchStatus.COMPLETED);
            assertThat(entry.getStartedAt()).as("round %d", round).isNotNull();
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("an unmark beside the mark that would finish a series leaves the status that fits the episodes")
    void unmarkBesideLastMark() {
        for (int round = 0; round < 25; round++) {
            Title found = series("Mark and unmark " + round);
            Episode first = episode(found, 1, 1, daysAgo(30));
            Episode second = episode(found, 1, 2, daysAgo(23));
            inLibrary(found, WatchStatus.WATCHING);
            watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null);

            List<Throwable> failures = together(List.of(
                    () -> watchlist.logEpisodeWatched(user.getId(), second.getId(), Instant.now(), null),
                    () -> watchlist.unmarkEpisode(user.getId(), first.getId())));

            // Whichever went first: the second is watched and the first is
            // not, so the series is part-way through.
            assertThat(failures).as("round %d", round).isEmpty();
            assertThat(item(found).getStatus()).as("round %d", round).isEqualTo(WatchStatus.WATCHING);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a film logged by hand beside a sync of it ends Watched, and neither fails")
    void filmLoggedBesideASync() {
        // Both write the entry of a film on the Watchlist.
        for (int round = 0; round < 25; round++) {
            Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Tap and sync " + round));
            inLibrary(film, WatchStatus.WATCHLIST);
            String syncRef = "test:film-" + film.getId();

            List<Throwable> failures = together(List.of(
                    () -> watchlist.logMovieWatched(user.getId(), film.getId(), Instant.now(), null),
                    () -> watchlist.logMovieWatched(user.getId(), film.getId(),
                            Instant.now().minus(1, ChronoUnit.HOURS), null, WatchOrigin.STREAMING_SYNC, syncRef)));

            assertThat(failures).as("round %d", round).isEmpty();
            assertThat(item(film).getStatus()).as("round %d", round).isEqualTo(WatchStatus.COMPLETED);
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("a sync's old episode that waited behind 'Watched' leaves the series Watched")
    void syncBehindWatchedDoesNotReopen() throws Exception {
        // The sync reads the entry as Watching, then waits for its turn while
        // the person sets the series to Watched. Its rule for a series
        // already Watched has to be asked of the entry as it is after the
        // wait: a sync never moves a title out of Watched (#187).
        Title found = series("Set to Watched meanwhile");
        Episode first = episode(found, 1, 1, daysAgo(30));
        episode(found, 1, 2, daysAgo(23));
        inLibrary(found, WatchStatus.WATCHING);
        Long entryId = item(found).getId();

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> sync = new TransactionTemplate(transactions).execute(tx -> {
                WatchlistItem held = items.findById(entryId).orElseThrow();
                assertThat(items.lockAndRefresh(held)).isTrue();
                Future<?> running = pool.submit(() -> watchlist.logEpisodeWatched(user.getId(), first.getId(),
                        Instant.now().minus(1, ChronoUnit.DAYS), null,
                        WatchOrigin.STREAMING_SYNC, "test:behind-watched-" + entryId));
                awaitWaiting(1);
                // Watched without ticking the episodes, as the taste deck writes it.
                held.transitionTo(WatchStatus.COMPLETED);
                return running;
            });
            sync.get(30, TimeUnit.SECONDS);
        }

        assertThat(episodeWatches.countByUserIdAndTitleId(user.getId(), found.getId())).isEqualTo(1);
        assertThat(item(found).getStatus()).isEqualTo(WatchStatus.COMPLETED);
    }

    @Test
    @Timeout(60)
    @DisplayName("a mark whose entry is removed while it waits is kept, and adds the series again")
    void entryRemovedWhileAMarkWaits() throws Exception {
        Title found = series("Removed meanwhile");
        Episode first = episode(found, 1, 1, daysAgo(30));
        episode(found, 1, 2, daysAgo(23));
        inLibrary(found, WatchStatus.WATCHING);
        Long entryId = item(found).getId();

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> mark = new TransactionTemplate(transactions).execute(tx -> {
                WatchlistItem held = items.findById(entryId).orElseThrow();
                assertThat(items.lockAndRefresh(held)).isTrue();
                Future<?> running = pool.submit(
                        () -> watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null));
                awaitWaiting(1);
                items.delete(held);
                return running;
            });
            mark.get(30, TimeUnit.SECONDS);
        }

        // The viewing is kept. A mark by hand of a series that is not in the
        // library adds it (#407), and that is what this one found.
        assertThat(episodeWatches.countByUserIdAndTitleId(user.getId(), found.getId())).isEqualTo(1);
        WatchlistItem again = item(found);
        assertThat(again.getId()).isNotEqualTo(entryId);
        assertThat(again.getStatus()).isEqualTo(WatchStatus.WATCHING);
    }

    @Test
    @DisplayName("an entry made straight as Watching starts with its first episode")
    void firstMarkStartsTheSeries() {
        Title synced = series("Added as Watching");
        Episode first = episode(synced, 1, 1, daysAgo(30));
        episode(synced, 1, 2, daysAgo(23));
        inLibrary(synced, WatchStatus.WATCHING);
        assertThat(item(synced).getStartedAt()).isNull();

        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null);

        assertThat(item(synced).getStatus()).isEqualTo(WatchStatus.WATCHING);
        assertThat(item(synced).getStartedAt()).isNotNull();
    }

    @Test
    @DisplayName("logging a film that is not in the library adds it as Watched")
    void firstFilmLogAddsFilm() {
        Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Found film"));

        watchlist.logMovieWatched(user.getId(), film.getId(), Instant.now(), null, "ref-" + System.nanoTime());

        assertThat(item(film).getStatus()).isEqualTo(WatchStatus.COMPLETED);
        assertThat(item(film).getCompletedAt()).isNotNull();
    }

    @Test
    @DisplayName("a sync or an import that logs a title outside the library leaves it outside")
    void otherOriginsDoNotAdd() {
        Title show = series("Synced");
        Episode first = episode(show, 1, 1, daysAgo(30));
        Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Imported film"));

        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now(), null,
                WatchOrigin.STREAMING_SYNC, "sync-" + System.nanoTime());
        watchlist.logMovieWatched(user.getId(), film.getId(), Instant.now(), null,
                WatchOrigin.FILE_IMPORT, "import-" + System.nanoTime());

        assertThat(items.findByUserIdAndTitleId(user.getId(), show.getId())).isEmpty();
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isEmpty();
    }

    // --- what the person set aside (#479) -------------------------------------

    private void synced(Episode episode, Instant watchedAt) {
        watchlist.logEpisodeWatched(user.getId(), episode.getId(), watchedAt, null,
                WatchOrigin.STREAMING_SYNC, "sync-" + System.nanoTime());
    }

    @Test
    @DisplayName("a sync's viewing from before a series was dropped or put on hold ticks it and leaves it there")
    void historyDoesNotBringBackWhatWasSetAside() {
        for (WatchStatus aside : List.of(WatchStatus.DROPPED, WatchStatus.ON_HOLD)) {
            Title show = series("Set aside " + aside);
            Episode first = episode(show, 1, 1, daysAgo(300));
            episode(show, 1, 2, daysAgo(293));
            inLibrary(show, aside);

            synced(first, Instant.now().minus(200, ChronoUnit.DAYS));

            assertThat(item(show).getStatus()).isEqualTo(aside);
            assertThat(episodeWatches.countByUserIdAndTitleId(user.getId(), show.getId())).isEqualTo(1);
            assertThat(upNext()).noneMatch(next -> next.title().getId().equals(show.getId()));
        }
    }

    @Test
    @DisplayName("an episode watched after that takes the series up again, from a sync and by hand")
    void watchingAgainTakesItUp() {
        Title onPlex = series("Dropped, then watched on Plex");
        Episode there = episode(onPlex, 1, 1, daysAgo(300));
        episode(onPlex, 1, 2, daysAgo(293));
        inLibrary(onPlex, WatchStatus.DROPPED);
        Title byHand = series("Dropped, then ticked for last year");
        Episode ticked = episode(byHand, 1, 1, daysAgo(300));
        episode(byHand, 1, 2, daysAgo(293));
        inLibrary(byHand, WatchStatus.DROPPED);

        synced(there, Instant.now().plusSeconds(1));
        watchlist.logEpisodeWatched(user.getId(), ticked.getId(), Instant.now().minus(200, ChronoUnit.DAYS), null);

        assertThat(item(onPlex).getStatus()).isEqualTo(WatchStatus.WATCHING);
        assertThat(item(byHand).getStatus()).isEqualTo(WatchStatus.WATCHING);
    }

    @Test
    @DisplayName("a file never takes up what was set aside, and neither does an old viewing of a film")
    void filesAndFilmsLeaveItAsWell() {
        Title show = series("Dropped, then imported");
        Episode first = episode(show, 1, 1, daysAgo(300));
        inLibrary(show, WatchStatus.DROPPED);
        Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Not to the end"));
        inLibrary(film, WatchStatus.DROPPED);

        watchlist.logEpisodeWatched(user.getId(), first.getId(), Instant.now().plusSeconds(1), null,
                WatchOrigin.FILE_IMPORT, "file-" + System.nanoTime());
        watchlist.logMovieWatched(user.getId(), film.getId(), Instant.now().minus(200, ChronoUnit.DAYS), null,
                WatchOrigin.STREAMING_SYNC, "sync-" + System.nanoTime());

        assertThat(item(show).getStatus()).isEqualTo(WatchStatus.DROPPED);
        assertThat(item(film).getStatus()).isEqualTo(WatchStatus.DROPPED);
    }

    // --- deleting a viewing of a film (#411) ---------------------------------

    @Test
    @DisplayName("deleting one of two viewings leaves a film Watched; deleting the last returns it to the Watchlist")
    void filmStaysWatchedWhileAViewingIsLeft() {
        Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Logged twice"));
        inLibrary(film, WatchStatus.WATCHLIST);
        WatchEvent first = watchlist.logMovieWatched(user.getId(), film.getId(),
                Instant.now().minus(2, ChronoUnit.DAYS), null, "a-" + System.nanoTime());
        WatchEvent second = watchlist.logMovieWatched(user.getId(), film.getId(),
                Instant.now().minus(1, ChronoUnit.DAYS), null, "b-" + System.nanoTime());
        assertThat(second.isRewatch()).isTrue();
        finishedDaysAgo(film, 1);
        Instant finished = item(film).getCompletedAt();

        watchlist.deleteWatchEvent(user.getId(), first.getId());

        assertThat(item(film).getStatus()).isEqualTo(WatchStatus.COMPLETED);
        assertThat(item(film).getCompletedAt()).isEqualTo(finished);
        // The one left is the first viewing now, not a rewatch of nothing.
        assertThat(watchEvents.findById(second.getId()).orElseThrow().isRewatch()).isFalse();

        watchlist.deleteWatchEvent(user.getId(), second.getId());

        assertThat(item(film).getStatus()).isEqualTo(WatchStatus.WATCHLIST);
    }

    @Test
    @DisplayName("a film put back on the Watchlist by hand stays there when a viewing is deleted")
    void filmPutBackStaysPutBack() {
        Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Want to see again"));
        inLibrary(film, WatchStatus.WATCHLIST);
        WatchEvent first = watchlist.logMovieWatched(user.getId(), film.getId(),
                Instant.now().minus(2, ChronoUnit.DAYS), null, "d-" + System.nanoTime());
        watchlist.logMovieWatched(user.getId(), film.getId(),
                Instant.now().minus(1, ChronoUnit.DAYS), null, "e-" + System.nanoTime());
        watchlist.updateStatus(user.getId(), item(film).getId(), WatchStatus.WATCHLIST);

        watchlist.deleteWatchEvent(user.getId(), first.getId());

        assertThat(item(film).getStatus()).isEqualTo(WatchStatus.WATCHLIST);
    }

    @Test
    @DisplayName("deleting a viewing does not take a film off hold")
    void filmOnHoldIsLeftAlone() {
        Title film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Half watched"));
        inLibrary(film, WatchStatus.WATCHLIST);
        WatchEvent only = watchlist.logMovieWatched(user.getId(), film.getId(), Instant.now(), null,
                "c-" + System.nanoTime());
        watchlist.updateStatus(user.getId(), item(film).getId(), WatchStatus.ON_HOLD);

        watchlist.deleteWatchEvent(user.getId(), only.getId());

        assertThat(item(film).getStatus()).isEqualTo(WatchStatus.ON_HOLD);
    }
}
