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
import com.dhuelin.dev.watchguru.imports.service.ImportWriter;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter;
import com.dhuelin.dev.watchguru.streaming.service.StreamingWatchWriter.Outcome;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.domain.WatchEvent;
import com.dhuelin.dev.watchguru.tracking.domain.WatchOrigin;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.EpisodeWatchRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.service.SameViewing;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
    @Autowired private StreamingServiceRepository services;
    @Autowired private JdbcTemplate jdbc;

    private AppUser user;
    private Title series;
    private Episode episode;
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

    /** A file's row for the episode: a day, and no time. */
    private boolean imported(LocalDate day) {
        return files.write(user, episodeRow("file:" + next++, day));
    }

    private boolean filmImported(LocalDate day) {
        return files.write(user, filmRow("file:" + next++, day));
    }

    private void tickedByHand(Instant at) {
        watchlist.logEpisodeWatched(user.getId(), episode.getId(), at, null, "tick-" + next++);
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
    @DisplayName("what a person logs by hand is always recorded")
    void byHandAlwaysCounts() {
        reported(plex, evening);

        tickedByHand(evening.plus(1, ChronoUnit.HOURS));

        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);
    }

    // --- files --------------------------------------------------------------

    @Test
    @DisplayName("a file's row for a day a service already reported is the same viewing")
    void fileAfterSync() {
        reported(plex, evening);
        LocalDate thatDay = LocalDate.ofInstant(evening, user.zone());

        assertThat(imported(thatDay)).isFalse();
        // And an older row for the episode is history that is already marked.
        assertThat(imported(thatDay.minusYears(1))).isFalse();

        assertThat(viewings()).hasSize(1);
    }

    @Test
    @DisplayName("a sync after a file leaves alone what the file brought")
    void syncAfterFile() {
        // The old tracker has the day it was ticked there, two days after the evening.
        LocalDate ticked = LocalDate.ofInstant(evening, user.zone()).plusDays(2);
        assertThat(imported(ticked)).isTrue();

        assertThat(reported(trakt, evening)).isEqualTo(Outcome.SAME_VIEWING);

        assertThat(viewings()).singleElement()
                .satisfies(viewing -> assertThat(viewing.getOrigin()).isEqualTo(WatchOrigin.FILE_IMPORT));
    }

    @Test
    @DisplayName("a file does not add a viewing to what was ticked by hand")
    void fileAfterATick() {
        tickedByHand(Instant.now());

        assertThat(imported(LocalDate.ofInstant(evening, user.zone()))).isFalse();

        assertThat(viewings()).hasSize(1);
    }

    @Test
    @DisplayName("a file's day can be one off: the day before and the day after are the same viewing")
    void fileDayOneOff() {
        // Scrobbled live, late in the evening, so the file is not history the mark was made after.
        Instant lateEvening = Instant.parse("2024-03-09T23:40:00Z");
        reported(plex, lateEvening);
        recordedLive();
        LocalDate thatDay = LocalDate.ofInstant(lateEvening, user.zone());

        // Ticked in the old tracker after midnight, or its day is the day in another time zone.
        assertThat(imported(thatDay.plusDays(1))).isFalse();
        assertThat(imported(thatDay.minusDays(1))).isFalse();
        // Three days on is another evening in front of it.
        assertThat(imported(thatDay.plusDays(3))).isTrue();

        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);
    }

    @Test
    @DisplayName("a film from a file and from a service is one viewing, in either order")
    void filmFromAFileAndAService() {
        LocalDate thatDay = LocalDate.ofInstant(evening, user.zone());
        assertThat(filmImported(thatDay)).isTrue();
        assertThat(filmReported(trakt, evening)).isEqualTo(Outcome.SAME_VIEWING);
        assertThat(filmImported(thatDay.plusDays(1))).isFalse();

        assertThat(watchEvents.findByUserIdAndTitleIdOrderByWatchedAtDesc(user.getId(), film.getId())).hasSize(1);
    }

    @Test
    @DisplayName("one file's rows months apart are each a viewing; the same day twice is one")
    void oneFilesOwnRows() {
        LocalDate day = LocalDate.ofInstant(evening, user.zone());

        assertThat(imported(day)).isTrue();
        assertThat(imported(day.plusMonths(8))).isTrue();
        assertThat(imported(day)).isFalse();

        assertThat(viewings()).extracting(WatchEvent::isRewatch).containsExactly(false, true);
    }
}
