package com.dhuelin.dev.watchguru.tracking;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.imports.service.ImportWriter;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter;
import com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter.Outcome;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.EpisodeWatch;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.SameViewing;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One viewing is recorded once, however many sources report it (#409).
 *
 * <p>At the two writers every sync and every import goes through: a Plex
 * webhook, a Plex sync and a Trakt sync all end in
 * {@link StreamingWatchWriter#write}, and every file in
 * {@link ImportWriter#write}. What a person logs by hand goes through
 * {@link WatchlistService}.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class SameViewingTest {

    @Autowired private StreamingWatchWriter streaming;
    @Autowired private ImportWriter files;
    @Autowired private WatchlistService watchlist;
    @Autowired private AppUserRepository users;
    @Autowired private TitleRepository titles;
    @Autowired private SeasonRepository seasons;
    @Autowired private EpisodeRepository episodes;
    @Autowired private WatchEventRepository watchEvents;
    @Autowired private EpisodeWatchRepository episodeWatches;
    @Autowired private WatchlistItemRepository items;
    @Autowired private ImportService imports;
    @Autowired private StreamingServiceRepository services;
    @Autowired private JdbcTemplate jdbc;

    private AppUser user;
    private Title series;
    private Episode episode;
    private Episode secondEpisode;
    private Title film;
    private Long plex;
    private Long trakt;
    private int next;

    /** An evening long before anything here was recorded. */
    private final Instant evening = Instant.parse("2024-03-09T20:15:00Z");

    @BeforeEach
    void setUp() {
        long seed = TestIds.next();
        user = users.save(new AppUser("viewer-" + seed + "@example.com", "Viewer"));
        series = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Severance " + seed));
        Season season = seasons.save(new Season(series, 1));
        episode = episodes.save(new Episode(season, 1));
        secondEpisode = episodes.save(new Episode(season, 2));
        film = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Heat " + seed));
        plex = services.findBySlug("plex").orElseThrow().getId();
        trakt = services.findBySlug("trakt").orElseThrow().getId();
    }

    // --- what the tests do --------------------------------------------------

    /** A linked service reports the episode, under a reference of its own. */
    private Outcome reported(Long service, Instant at) {
        return streaming.write(user, episodeRow(service + ":" + next++, LocalDate.ofInstant(at, user.zone())),
                service, at);
    }

    private Outcome filmReported(Long service, Instant at) {
        return streaming.write(user, filmRow(service + ":" + next++, LocalDate.ofInstant(at, user.zone())),
                service, at);
    }

    /** A row of a TV Time file for the episode: a day, and no time. Null is a row with no date. */
    private boolean imported(LocalDate day) {
        return imported("tvtime", day);
    }

    /** A row of that tracker's file, under a reference of its own. */
    private boolean imported(String tracker, LocalDate day) {
        return files.write(user, episodeRow(tracker + ":" + next++, day));
    }

    private boolean filmImported(String tracker, LocalDate day) {
        return files.write(user, filmRow(tracker + ":" + next++, day));
    }

    private void tickedByHand(Instant at) {
        watchlist.logEpisodeWatched(user.getId(), episode.getId(), at, null, "tick-" + next++);
    }

    private void filmLoggedByHand(Instant at) {
        watchlist.logMovieWatched(user.getId(), film.getId(), at, null, "film-" + next++);
    }

    private MatchedRow episodeRow(String ref, LocalDate day) {
        ImportRow row = new ImportRow(ref, series.getPrimaryTitle(), null, null, TitleType.TV_SERIES, 1, 1, null, day, null);
        return MatchedRow.matched(row, series.getId(), series.getPrimaryTitle(), episode.getId(), "S01E01", null);
    }

    private MatchedRow filmRow(String ref, LocalDate day) {
        ImportRow row = new ImportRow(ref, film.getPrimaryTitle(), null, null, TitleType.MOVIE, null, null, null, day, null);
        return MatchedRow.matched(row, film.getId(), film.getPrimaryTitle(), null, null, null);
    }

    /** As if everything recorded so far had been recorded that long ago. */
    private void recordedEarlier(Duration ago) {
        jdbc.update("UPDATE watch_event SET created_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(ago)), user.getId());
    }

    /** As if every viewing so far had been recorded the moment it happened, as a webhook does. */
    private void recordedLive() {
        jdbc.update("UPDATE watch_event SET created_at = watched_at WHERE user_id = ?", user.getId());
    }

    private List<WatchEvent> filmViewings() {
        return watchEvents.findByUserIdAndTitleIdOrderByWatchedAtDesc(user.getId(), film.getId());
    }

    private List<WatchEvent> viewings() {
        return watchEvents.findByUserIdAndEpisodeId(user.getId(), episode.getId()).stream()
                .sorted(Comparator.comparing(WatchEvent::getWatchedAt)).toList();
    }

    private int timesWatched() {
        return episodeWatches.findByUserIdAndEpisodeId(user.getId(), episode.getId()).orElseThrow().getWatchCount();
    }

    // --- the same viewing, reported twice -----------------------------------

    @Test
    @DisplayName("an evening that Plex and Trakt both report is one viewing")
    void twoServicesOneEvening() {
        // Plex's webhook arrives as the episode ends.
        assertThat(reported(plex, evening)).isEqualTo(Outcome.WRITTEN);
        recordedLive();
        // Plex scrobbles to Trakt, which stamps a time of its own, and Trakt is read later.
        assertThat(reported(trakt, evening.plus(47, ChronoUnit.MINUTES))).isEqualTo(Outcome.SAME_VIEWING);

        assertThat(viewings()).singleElement().satisfies(viewing -> {
            assertThat(viewing.isRewatch()).isFalse();
            assertThat(viewing.getStreamingService().getId()).isEqualTo(plex);
        });
        assertThat(timesWatched()).isEqualTo(1);
    }

    @Test
    @DisplayName("the order the two services arrive in does not matter")
    void eitherOrder() {
        assertThat(reported(trakt, evening.plus(47, ChronoUnit.MINUTES))).isEqualTo(Outcome.WRITTEN);
        assertThat(reported(plex, evening)).isEqualTo(Outcome.SAME_VIEWING);

        assertThat(viewings()).hasSize(1);
    }

    @Test
    @DisplayName("a rewatch that both services report is one more viewing, not two")
    void rewatchFromTwoServices() {
        reported(plex, evening);
        recordedLive();
        reported(trakt, evening.plus(5, ChronoUnit.MINUTES));
        Instant aYearOn = evening.plus(365, ChronoUnit.DAYS);

        assertThat(reported(plex, aYearOn)).isEqualTo(Outcome.WRITTEN);
        recordedLive();
        assertThat(reported(trakt, aYearOn.plus(5, ChronoUnit.MINUTES))).isEqualTo(Outcome.SAME_VIEWING);

        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);
        assertThat(timesWatched()).isEqualTo(2);
    }

    @Test
    @DisplayName("more than half a day apart is another viewing")
    void outsideTheWindow() {
        reported(trakt, evening);

        assertThat(reported(trakt, evening.plus(SameViewing.WINDOW).plusSeconds(1))).isEqualTo(Outcome.WRITTEN);
        assertThat(reported(trakt, evening.minus(SameViewing.WINDOW).minusSeconds(1))).isEqualTo(Outcome.WRITTEN);
        // And half a day, to the second, is still the same one.
        assertThat(reported(trakt, evening.plus(SameViewing.WINDOW).plusSeconds(1).plus(SameViewing.WINDOW)))
                .isEqualTo(Outcome.SAME_VIEWING);

        assertThat(viewings()).hasSize(3);
    }

    @Test
    @DisplayName("a film that two services report is one viewing too")
    void filmFromTwoServices() {
        assertThat(filmReported(plex, evening)).isEqualTo(Outcome.WRITTEN);
        recordedLive();
        assertThat(filmReported(trakt, evening.plus(2, ChronoUnit.HOURS))).isEqualTo(Outcome.SAME_VIEWING);
        // The episode of another title that same evening is nobody's duplicate.
        assertThat(reported(trakt, evening)).isEqualTo(Outcome.WRITTEN);

        assertThat(watchEvents.findByUserIdAndTitleIdOrderByWatchedAtDesc(user.getId(), film.getId())).hasSize(1);
    }

    @Test
    @DisplayName("a service's own history keeps its rewatches")
    void oneServicesOwnRewatches() {
        // A first sync reads years of one service's history, newest first.
        assertThat(reported(trakt, evening.plus(400, ChronoUnit.DAYS))).isEqualTo(Outcome.WRITTEN);
        assertThat(reported(trakt, evening)).isEqualTo(Outcome.WRITTEN);

        assertThat(viewings()).hasSize(2);
        assertThat(timesWatched()).isEqualTo(2);
    }

    @Test
    @DisplayName("a second service's history fills gaps: nothing is added to what the first brought")
    void secondServiceFillsGaps() {
        // Trakt was connected first and brought the episode.
        reported(trakt, evening);

        // Plex, connected afterwards, has it under dates of its own.
        assertThat(reported(plex, evening.plus(30, ChronoUnit.DAYS))).isEqualTo(Outcome.SAME_VIEWING);
        assertThat(reported(plex, evening.minus(700, ChronoUnit.DAYS))).isEqualTo(Outcome.SAME_VIEWING);
        // And a film that only Plex knows.
        assertThat(filmReported(plex, evening)).isEqualTo(Outcome.WRITTEN);

        assertThat(viewings()).hasSize(1);
        assertThat(timesWatched()).isEqualTo(1);
    }

    @Test
    @DisplayName("what another service reports for a time after the mark was made is a rewatch")
    void newsFromAnotherService() {
        reported(trakt, evening);
        // Trakt brought it a year ago; Plex reports last night.
        recordedEarlier(Duration.ofDays(365));
        Instant lastNight = Instant.now().minus(1, ChronoUnit.DAYS);

        assertThat(reported(plex, lastNight)).isEqualTo(Outcome.WRITTEN);

        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);
    }

    // --- history about what is already marked -------------------------------

    @Test
    @DisplayName("a first sync leaves alone what was ticked by hand, whenever that was")
    void historyMeetsATick() {
        // Ticked a week after watching, as people do; the sync is connected today.
        tickedByHand(evening.plus(7, ChronoUnit.DAYS));

        assertThat(reported(trakt, evening)).isEqualTo(Outcome.SAME_VIEWING);

        assertThat(viewings()).singleElement().satisfies(viewing -> {
            assertThat(viewing.getOrigin()).isEqualTo(WatchOrigin.MANUAL);
            assertThat(viewing.isRewatch()).isFalse();
        });
        assertThat(timesWatched()).isEqualTo(1);
    }

    @Test
    @DisplayName("a viewing after the tick was made is a rewatch")
    void viewingAfterTheTick() {
        tickedByHand(evening);
        // The tick was made a year ago; the service reports last night.
        recordedEarlier(Duration.ofDays(365));
        Instant lastNight = Instant.now().minus(1, ChronoUnit.DAYS);

        assertThat(reported(plex, lastNight)).isEqualTo(Outcome.WRITTEN);

        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);
    }

    @Test
    @DisplayName("a tick made days after the evening, and the sync that catches up later, are one viewing")
    void tickBeforeTheSyncCatchesUp() {
        Instant threeDaysAgo = Instant.now().minus(3, ChronoUnit.DAYS);
        // The sync was down, so the person ticked the episode the next day, dated then.
        tickedByHand(threeDaysAgo.plus(1, ChronoUnit.DAYS));
        recordedEarlier(Duration.ofDays(2));

        assertThat(reported(plex, threeDaysAgo)).isEqualTo(Outcome.SAME_VIEWING);

        assertThat(viewings()).hasSize(1);
    }

    @Test
    @DisplayName("a film logged by hand is left alone by history, and watched again later is a rewatch")
    void filmLoggedByHandMeetsHistory() {
        filmLoggedByHand(evening.plus(3, ChronoUnit.DAYS));

        assertThat(filmReported(trakt, evening)).isEqualTo(Outcome.SAME_VIEWING);
        assertThat(filmViewings()).hasSize(1);

        recordedEarlier(Duration.ofDays(365));
        assertThat(filmReported(plex, Instant.now().minus(1, ChronoUnit.DAYS))).isEqualTo(Outcome.WRITTEN);
        assertThat(filmViewings()).hasSize(2).first()
                .satisfies(viewing -> assertThat(viewing.isRewatch()).isTrue());
    }

    @Test
    @DisplayName("an undated tick takes the first source's date, and a second source adds nothing")
    void undatedTickMeetsTwoSources() {
        // The series was set to Watched: every episode ticked, without a date or a viewing (#168).
        episodeWatches.save(new EpisodeWatch(user, episode, null));

        assertThat(reported(trakt, evening)).isEqualTo(Outcome.WRITTEN);
        assertThat(reported(plex, evening.plus(40, ChronoUnit.DAYS))).isEqualTo(Outcome.SAME_VIEWING);
        assertThat(imported(LocalDate.ofInstant(evening, user.zone()).plusDays(9))).isFalse();

        assertThat(viewings()).singleElement().satisfies(viewing -> assertThat(viewing.isRewatch()).isFalse());
        assertThat(timesWatched()).isEqualTo(1);
        assertThat(episodeWatches.findByUserIdAndEpisodeId(user.getId(), episode.getId()).orElseThrow()
                .getWatchedAt()).isEqualTo(evening);
    }

    @Test
    @DisplayName("somebody else's viewing of the same episode and film is not this person's")
    void anotherPersonsViewing() {
        AppUser other = users.save(new AppUser("other-" + TestIds.next() + "@example.com", "Other"));
        LocalDate day = LocalDate.ofInstant(evening, other.zone());
        streaming.write(other, episodeRow("trakt:other-episode", day), trakt, evening);
        streaming.write(other, filmRow("trakt:other-film", day), trakt, evening);
        watchlist.logEpisodeWatched(other.getId(), episode.getId(), Instant.now(), null, "other-tick");

        // What a service reports for this person is theirs.
        assertThat(reported(plex, evening)).isEqualTo(Outcome.WRITTEN);
        assertThat(filmReported(plex, evening)).isEqualTo(Outcome.WRITTEN);
        // And so is what a third person's file holds.
        AppUser third = users.save(new AppUser("third-" + TestIds.next() + "@example.com", "Third"));
        assertThat(files.write(third, episodeRow("netflix:third-episode", day))).isTrue();
        assertThat(files.write(third, filmRow("netflix:third-film", day))).isTrue();

        assertThat(viewings()).hasSize(1);
        assertThat(filmViewings()).hasSize(1);
    }

    @Test
    @DisplayName("an episode ticked after a service recorded it is that viewing, not a rewatch")
    void tickAfterTheReport() {
        reported(plex, evening);

        WatchEvent answered = watchlist.logEpisodeWatched(
                user.getId(), episode.getId(), evening.plus(1, ChronoUnit.HOURS), null, "late-tick");

        assertThat(viewings()).singleElement().satisfies(viewing -> {
            assertThat(viewing.getId()).isEqualTo(answered.getId());
            assertThat(viewing.getWatchedAt()).isEqualTo(evening);
            assertThat(viewing.isRewatch()).isFalse();
        });
        assertThat(episodeWatches.findByUserIdAndEpisodeId(user.getId(), episode.getId()).orElseThrow()
                .getWatchCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("such a tick still takes the series up again, as any mark by hand does")
    void tickAfterTheReportTakesItUp() {
        reported(plex, evening);
        WatchlistItem item = items.findByUserIdAndTitleId(user.getId(), series.getId()).orElseThrow();
        item.transitionTo(WatchStatus.ON_HOLD);
        items.save(item);

        tickedByHand(evening.plus(1, ChronoUnit.HOURS));

        assertThat(viewings()).hasSize(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId()).orElseThrow().getStatus())
                .isNotEqualTo(WatchStatus.ON_HOLD);
    }

    @Test
    @DisplayName("what a person logs by hand is recorded otherwise: later, another episode, over their own, a film")
    void byHandCounts() {
        reported(plex, evening);
        tickedByHand(evening.plus(13, ChronoUnit.HOURS));
        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);

        watchlist.logEpisodeWatched(user.getId(), secondEpisode.getId(), evening, null, "second");
        assertThat(watchEvents.findByUserIdAndEpisodeId(user.getId(), secondEpisode.getId())).hasSize(1);
        watchlist.logEpisodeWatched(user.getId(), secondEpisode.getId(), evening, null, "second-again");
        assertThat(watchEvents.findByUserIdAndEpisodeId(user.getId(), secondEpisode.getId())).hasSize(2);

        filmReported(plex, evening);
        filmLoggedByHand(evening.plus(1, ChronoUnit.HOURS));
        assertThat(filmViewings()).hasSize(2);
    }

    // --- files: history that fills gaps ------------------------------------

    @Test
    @DisplayName("a file adds nothing to an episode a service brought, whatever the row's date")
    void fileAfterSync() {
        // Scrobbled live that evening, so the file is not history the mark was made after.
        reported(plex, evening);
        recordedLive();
        LocalDate thatDay = LocalDate.ofInstant(evening, user.zone());

        assertThat(imported(thatDay)).isFalse();
        // The day in UTC, or ticked after midnight.
        assertThat(imported(thatDay.plusDays(1))).isFalse();
        // Ticked or rated in the other tracker days later.
        assertThat(imported(thatDay.plusDays(3))).isFalse();
        // Marked there long before.
        assertThat(imported(thatDay.minusYears(1))).isFalse();
        // A row with no date says nothing about when.
        assertThat(imported((LocalDate) null)).isFalse();

        assertThat(viewings()).singleElement()
                .satisfies(viewing -> assertThat(viewing.getOrigin()).isEqualTo(WatchOrigin.STREAMING_SYNC));
        assertThat(timesWatched()).isEqualTo(1);
    }

    @Test
    @DisplayName("a file fills the gaps in a series: the episode a service has is left, the next one is added")
    void fileFillsGapsBetweenEpisodes() {
        reported(plex, evening);
        LocalDate day = LocalDate.ofInstant(evening, user.zone());
        ImportRow next = new ImportRow("tvtime:second", series.getPrimaryTitle(), null, null,
                TitleType.TV_SERIES, 1, 2, null, day, null);

        assertThat(imported(day)).isFalse();
        assertThat(files.write(user, MatchedRow.matched(next, series.getId(), series.getPrimaryTitle(),
                secondEpisode.getId(), "S01E02", null))).isTrue();

        assertThat(watchEvents.findByUserIdAndEpisodeId(user.getId(), secondEpisode.getId())).singleElement()
                .satisfies(viewing -> assertThat(viewing.getOrigin()).isEqualTo(WatchOrigin.FILE_IMPORT));
        assertThat(viewings()).hasSize(1);
    }

    @Test
    @DisplayName("a sync after a file leaves alone what the file brought, and what comes later is a rewatch")
    void syncAfterFile() {
        // The old tracker has the day it was ticked there, two days after the evening.
        LocalDate ticked = LocalDate.ofInstant(evening, user.zone()).plusDays(2);
        assertThat(imported(ticked)).isTrue();

        assertThat(reported(trakt, evening)).isEqualTo(Outcome.SAME_VIEWING);
        assertThat(viewings()).singleElement()
                .satisfies(viewing -> assertThat(viewing.getOrigin()).isEqualTo(WatchOrigin.FILE_IMPORT));

        // The import was a year ago; last night the episode was on again.
        recordedEarlier(Duration.ofDays(365));
        assertThat(reported(trakt, Instant.now().minus(1, ChronoUnit.DAYS))).isEqualTo(Outcome.WRITTEN);
        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);
    }

    @Test
    @DisplayName("a file does not add a viewing to what was ticked by hand")
    void fileAfterATick() {
        tickedByHand(Instant.now());

        assertThat(imported(LocalDate.ofInstant(evening, user.zone()))).isFalse();
        assertThat(imported(LocalDate.now(user.zone()).plusDays(2))).isFalse();

        assertThat(viewings()).hasSize(1);
    }

    @Test
    @DisplayName("files of two trackers that hold the same viewing under different days add it once")
    void twoTrackers() {
        LocalDate day = LocalDate.ofInstant(evening, user.zone());

        // Watched on Netflix, ticked in TV Time three days later.
        assertThat(imported("netflix", day)).isTrue();
        assertThat(imported("tvtime", day.plusDays(3))).isFalse();
        // Rated on IMDb five days after the Letterboxd diary has it.
        assertThat(filmImported("letterboxd", day)).isTrue();
        assertThat(filmImported("imdb", day.plusDays(5))).isFalse();
        // A reference that names no tracker has no rows of its own.
        assertThat(files.write(user, filmRow("no tracker here", day.plusDays(9)))).isFalse();

        assertThat(viewings()).hasSize(1);
        assertThat(filmViewings()).hasSize(1);
    }

    @Test
    @DisplayName("one tracker's own rows are each a viewing, adjoining days too; the same row twice is caught by its reference")
    void oneTrackersOwnRows() {
        LocalDate day = LocalDate.ofInstant(evening, user.zone());

        // The app's own export holds every viewing, and comes back whole.
        assertThat(files.write(user, episodeRow("wg:first", day))).isTrue();
        assertThat(files.write(user, episodeRow("wg:second", day.plusDays(1)))).isTrue();
        assertThat(files.write(user, episodeRow("wg:third", day.plusMonths(8)))).isTrue();
        assertThat(filmImported("letterboxd", day)).isTrue();
        assertThat(filmImported("letterboxd", day.plusYears(1))).isTrue();

        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true, true);
        assertThat(filmViewings()).hasSize(2);

        // The same file again: the unique index on the reference, as before.
        assertThatThrownBy(() -> files.write(user, episodeRow("wg:first", day)))
                .isInstanceOfSatisfying(DataIntegrityViolationException.class, e -> assertThat(
                        com.dhuelin.dev.watchguru.common.DatabaseTrouble.isRecordedViewing(e)).isTrue());
        assertThat(viewings()).hasSize(3);
    }

    @Test
    @DisplayName("a row that adds no viewing adds no library entry either, and its rating counts where the title is kept")
    void skippedRowLeavesTheLibraryAlone() {
        // Watched, and since taken out of the library: the viewing stays in History.
        filmLoggedByHand(evening);
        WatchlistItem entry = items.findByUserIdAndTitleId(user.getId(), film.getId()).orElseThrow();
        watchlist.remove(user.getId(), entry.getId());
        LocalDate day = LocalDate.ofInstant(evening, user.zone());
        ImportRow rated = new ImportRow("letterboxd:" + next++, film.getPrimaryTitle(), null, null,
                TitleType.MOVIE, null, null, null, day, new BigDecimal("8"));
        MatchedRow row = MatchedRow.matched(rated, film.getId(), film.getPrimaryTitle(), null, null, null);

        assertThat(files.write(user, row)).isFalse();
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isEmpty();

        // The same for a series, which is kept: the entry stays as it is and takes the rating.
        tickedByHand(evening);
        WatchStatus before = items.findByUserIdAndTitleId(user.getId(), series.getId()).orElseThrow().getStatus();
        ImportRow ratedEpisode = new ImportRow("tvtime:" + next++, series.getPrimaryTitle(), null, null,
                TitleType.TV_SERIES, 1, 1, null, day, new BigDecimal("9"));
        assertThat(files.write(user, MatchedRow.matched(ratedEpisode, series.getId(), series.getPrimaryTitle(),
                episode.getId(), "S01E01", null))).isFalse();

        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).get().satisfies(kept -> {
            assertThat(kept.getStatus()).isEqualTo(before);
            assertThat(kept.getUserRating()).isEqualByComparingTo("9");
        });
    }

    @Test
    @DisplayName("an import says what it left out as already there")
    void importReportsWhatWasAlreadyThere() {
        reported(plex, evening);
        LocalDate day = LocalDate.ofInstant(evening, user.zone());

        ImportService.Result result = imports.commit(user, List.of(
                episodeRow("tvtime:" + next++, day.plusDays(2)),
                filmRow("tvtime:" + next++, day)));

        assertThat(result.imported()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(viewings()).hasSize(1);
        assertThat(filmViewings()).hasSize(1);
    }
}
