package com.dhuelin.dev.watchguru.tracking;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Anime;
import com.dhuelin.dev.watchguru.catalog.domain.Genre;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.GenreRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.TimeZones;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.service.DatabaseZones;
import com.dhuelin.dev.watchguru.tracking.service.StatsPeriod;
import com.dhuelin.dev.watchguru.tracking.service.StatsService;
import com.dhuelin.dev.watchguru.tracking.service.WatchStats;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That a period scopes the whole screen, not only its headline.
 *
 * <p>The failure this guards against is a screen whose parts do not add up:
 * "4 hours this month" above a genre breakdown of the last decade. Every
 * figure a period touches is checked here against the same data.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class StatsPeriodIntegrationTest {

    @Autowired
    private StatsService stats;
    @Autowired
    private DatabaseZones databaseZones;
    @Autowired
    private WatchlistService watchlist;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private GenreRepository genres;

    private AppUser user;
    private Title thisMonth;
    private Title lastYear;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("stats-" + seed + "@example.com", "Statistician"));

        thisMonth = titles.save(film("Recent " + seed, seed, 90));
        lastYear = titles.save(film("Ancient " + seed, seed + 1, 120));

        LocalDate today = LocalDate.now(user.zone());
        // Today, so it is inside every period.
        watchlist.logMovieWatched(user.getId(), thisMonth.getId(), Instant.now(), null);
        // Comfortably in a previous year, so only all-time includes it.
        watchlist.logMovieWatched(user.getId(), lastYear.getId(),
                today.minusYears(2).atStartOfDay(user.zone()).toInstant(), null);
    }

    private Title film(String name, long seed, int runtime) {
        Title title = new Title(TestIds.next(), TitleType.MOVIE, name);
        title.setRuntimeMinutes(runtime);
        return title;
    }

    @Test
    @DisplayName("all time counts both viewings")
    void allTime() {
        WatchStats all = stats.forUser(user.getId(), 12, StatsPeriod.ALL_TIME);

        assertThat(all.totalMovieViewings()).isEqualTo(2);
        assertThat(all.totalMinutes()).isEqualTo(210);
        assertThat(all.distinctTitles()).isEqualTo(2);
    }

    @Test
    @DisplayName("this month counts only the recent one, in every figure")
    void thisMonthScopesEverything() {
        WatchStats month = stats.forUser(user.getId(), 12, StatsPeriod.MONTH);

        assertThat(month.totalMovieViewings()).isEqualTo(1);
        assertThat(month.totalMinutes()).isEqualTo(90);
        assertThat(month.distinctTitles()).isEqualTo(1);
        // The breakdowns move with the headline, or the screen contradicts
        // itself.
        assertThat(month.topTitles()).singleElement()
                .satisfies(top -> assertThat(top.label()).isEqualTo(thisMonth.getPrimaryTitle()));
        assertThat(month.byMonth()).hasSize(1);
    }

    @Test
    @DisplayName("this year excludes a viewing from two years ago")
    void thisYear() {
        WatchStats year = stats.forUser(user.getId(), 12, StatsPeriod.YEAR);

        assertThat(year.totalMovieViewings()).isEqualTo(1);
        assertThat(year.topTitles()).extracting(WatchStats.Bucket::label)
                .doesNotContain(lastYear.getPrimaryTitle());
    }

    @Test
    @DisplayName("streaks stay whole-history whatever the period says")
    void streaksIgnoreThePeriod() {
        // "Your longest streak this month" is a different, much less
        // interesting number than the one people mean by a streak.
        WatchStats month = stats.forUser(user.getId(), 12, StatsPeriod.MONTH);
        WatchStats all = stats.forUser(user.getId(), 12, StatsPeriod.ALL_TIME);

        assertThat(month.longestStreakDays()).isEqualTo(all.longestStreakDays());
        assertThat(month.currentStreakDays()).isEqualTo(all.currentStreakDays());
    }

    @Test
    @DisplayName("the monthly wrap is last calendar month only, with its top titles (#257)")
    void monthlyWrap() {
        LocalDate first = LocalDate.now(user.zone()).withDayOfMonth(1);
        long seed = System.nanoTime();
        Title lastMonth = titles.save(film("Last month " + seed, seed + 5, 110));
        Title lastMonthToo = titles.save(film("Also last month " + seed, seed + 6, 95));
        watchlist.logMovieWatched(user.getId(), lastMonth.getId(),
                first.minusDays(1).atTime(20, 0).atZone(user.zone()).toInstant(), null);
        watchlist.logMovieWatched(user.getId(), lastMonthToo.getId(),
                first.minusMonths(1).atStartOfDay(user.zone()).toInstant(), null);

        var wrap = stats.lastMonth(user.getId());

        assertThat(wrap.year()).isEqualTo(first.minusMonths(1).getYear());
        assertThat(wrap.month()).isEqualTo(first.minusMonths(1).getMonthValue());
        // Not today's viewing, not the one two years ago.
        assertThat(wrap.films()).isEqualTo(2);
        assertThat(wrap.episodes()).isZero();
        assertThat(wrap.titles()).isEqualTo(2);
        assertThat(wrap.minutes()).isEqualTo(205);
        assertThat(wrap.topTitles()).extracting(t -> t.titleId())
                .containsExactly(lastMonth.getId(), lastMonthToo.getId());
    }

    @Test
    @DisplayName("a month with nothing in it is a wrap of zeroes")
    void emptyWrap() {
        AppUser fresh = users.save(new AppUser("wrap-" + System.nanoTime() + "@example.com", "Newcomer"));
        var wrap = stats.lastMonth(fresh.getId());
        assertThat(wrap.titles()).isZero();
        assertThat(wrap.topTitles()).isEmpty();
    }

    @Test
    @DisplayName("anime counts Japanese animation only, within the period (#263)")
    void anime() {
        Genre animation = genres.findByTmdbId(Anime.ANIMATION_GENRE)
                .orElseGet(() -> genres.save(new Genre(Anime.ANIMATION_GENRE, "Animation")));
        long seed = System.nanoTime();
        Title anime = film("Anime " + seed, seed + 2, 100);
        anime.setOriginalLanguage("ja");
        anime.getGenres().add(animation);
        Title cartoon = film("Cartoon " + seed, seed + 3, 80);
        cartoon.setOriginalLanguage("en");
        cartoon.getGenres().add(animation);
        Title drama = film("Drama " + seed, seed + 4, 70);
        drama.setOriginalLanguage("ja");
        titles.save(anime);
        titles.save(cartoon);
        titles.save(drama);
        Instant now = Instant.now();
        watchlist.logMovieWatched(user.getId(), anime.getId(), now, null);
        watchlist.logMovieWatched(user.getId(), cartoon.getId(), now, null);
        watchlist.logMovieWatched(user.getId(), drama.getId(), now, null);
        watchlist.logMovieWatched(user.getId(), anime.getId(),
                LocalDate.now(user.zone()).minusYears(2).atStartOfDay(user.zone()).toInstant(), null);

        WatchStats all = stats.forUser(user.getId(), 12, StatsPeriod.ALL_TIME);
        assertThat(all.anime().viewings()).isEqualTo(2);
        assertThat(all.anime().minutes()).isEqualTo(200);
        WatchStats month = stats.forUser(user.getId(), 12, StatsPeriod.MONTH);
        assertThat(month.anime().viewings()).isEqualTo(1);
        assertThat(month.anime().minutes()).isEqualTo(100);
        assertThat(stats.forUser(users.save(new AppUser("none-" + seed + "@example.com", "None")).getId(),
                12, StatsPeriod.ALL_TIME).anime().viewings()).isZero();
    }

    @Test
    @DisplayName("a period with nothing in it is zeroes, not an error")
    void emptyPeriod() {
        AppUser fresh = users.save(new AppUser("empty-" + System.nanoTime() + "@example.com", "Newcomer"));

        WatchStats month = stats.forUser(fresh.getId(), 12, StatsPeriod.MONTH);

        assertThat(month.totalMinutes()).isZero();
        assertThat(month.topTitles()).isEmpty();
        assertThat(month.byGenre()).isEmpty();
        assertThat(month.firstWatchedAt()).isNull();
    }

    @Test
    @DisplayName("the monthly series never runs past the period it sits under")
    void monthlySeriesFollowsThePeriod() {
        // Twelve months of bars under a "this month" heading would draw eleven
        // bars the figures above exclude.
        WatchStats month = stats.forUser(user.getId(), 12, StatsPeriod.MONTH);
        LocalDate today = LocalDate.now(ZoneId.of(user.getTimeZone()));

        assertThat(month.byMonth()).allSatisfy(bucket -> {
            assertThat(bucket.year()).isEqualTo(today.getYear());
            assertThat(bucket.month()).isEqualTo(today.getMonthValue());
        });
    }

    @Test
    @DisplayName("the activity grid covers the last half year whatever the period, in local days")
    void dailyActivityIgnoresThePeriod() {
        // The grid always shows the same 26 weeks: a heatmap that shrank to
        // one month under "this month" would be a different picture each tab.
        LocalDate today = LocalDate.now(user.zone());
        watchlist.logMovieWatched(user.getId(), lastYear.getId(),
                today.minusDays(40).atTime(21, 0).atZone(user.zone()).toInstant(), null);

        WatchStats month = stats.forUser(user.getId(), 12, StatsPeriod.MONTH);
        WatchStats all = stats.forUser(user.getId(), 12, StatsPeriod.ALL_TIME);

        assertThat(month.byDay()).isEqualTo(all.byDay());
        // Today's viewing and the one 40 days ago; the one two years ago is
        // outside the grid.
        assertThat(all.byDay()).extracting(WatchStats.DayBucket::date)
                .containsExactly(today.minusDays(40), today);
        assertThat(all.byDay().getLast().minutes()).isEqualTo(90);
    }

    @Test
    @DisplayName("a monthly series of any length asked for is answered, with ten years at most")
    void monthsAreBounded() {
        WatchStats huge = stats.forUser(user.getId(), Integer.MAX_VALUE, StatsPeriod.ALL_TIME);
        WatchStats none = stats.forUser(user.getId(), -5, StatsPeriod.ALL_TIME);

        assertThat(huge.totalMinutes()).isEqualTo(210);
        assertThat(none.totalMinutes()).isEqualTo(210);
    }

    @Test
    @DisplayName("months are cut in the user's zone, like days, and the oldest is a whole one (#477)")
    void monthsInTheUsersZone() {
        AppUser west = new AppUser("west-" + System.nanoTime() + "@example.com", "West");
        west.setTimeZone("America/Los_Angeles");
        west = users.save(west);
        LocalDate first = LocalDate.now(west.zone()).withDayOfMonth(1);
        // Eight in the evening on a month's last day: the next month in UTC.
        watchlist.logMovieWatched(west.getId(), thisMonth.getId(),
                first.minusMonths(1).minusDays(1).atTime(20, 0).atZone(west.zone()).toInstant(), null);
        // The first hour of the oldest month asked for, and the one before it.
        watchlist.logMovieWatched(west.getId(), lastYear.getId(),
                first.minusMonths(3).atStartOfDay(west.zone()).toInstant(), null);
        watchlist.logMovieWatched(west.getId(), lastYear.getId(),
                first.minusMonths(3).atStartOfDay(west.zone()).minusHours(1).toInstant(), null);

        var byMonth = stats.forUser(west.getId(), 3, StatsPeriod.ALL_TIME).byMonth();

        assertThat(byMonth).extracting(m -> LocalDate.of(m.year(), m.month(), 1))
                .containsExactly(first.minusMonths(3), first.minusMonths(2));
        assertThat(byMonth).allSatisfy(m -> assertThat(m.viewings()).isEqualTo(1));
    }

    @Test
    @DisplayName("a stored zone nobody knows, or an offset, reads as UTC rather than failing (#477)")
    void anUnusableZone() {
        for (String zone : new String[] {"Mars/Olympus", "GMT+02:00", "SystemV/PST8PDT", ""}) {
            user.setTimeZone(zone);
            user = users.save(user);
            assertThat(stats.forUser(user.getId(), 12, StatsPeriod.ALL_TIME).totalMovieViewings()).isEqualTo(2);
            assertThat(stats.strip(user.getId()).films()).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("every zone an account may have is one the database knows, by its own name or another (#477)")
    void everyZoneHasANameInTheDatabase() {
        assertThat(TimeZones.regions()).hasSizeGreaterThan(500).allSatisfy(id -> {
            String name = databaseZones.nameOf(ZoneId.of(id));
            assertThat(ZoneId.of(name).getRules()).as(id).isEqualTo(ZoneId.of(id).getRules());
        });
    }
}
