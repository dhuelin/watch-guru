package com.dhuelin.dev.watchguru.imports;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.catalog.domain.Season;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.EpisodeRepository;
import com.dhuelin.dev.watchguru.catalog.repository.SeasonRepository;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.MatchStatus;
import com.dhuelin.dev.watchguru.imports.domain.MatchedRow;
import com.dhuelin.dev.watchguru.imports.service.ImportParser;
import com.dhuelin.dev.watchguru.imports.service.ImportService;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.lists.ListStore;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchEventRepository;
import com.dhuelin.dev.watchguru.tracking.repository.WatchlistItemRepository;
import com.dhuelin.dev.watchguru.tracking.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Importing somebody's history, end to end.
 *
 * <p>The acceptance criteria on #21 are mostly about restraint: nothing is
 * written until the user has seen it, a second run of the same file duplicates
 * nothing, and a row that could not be matched is reported rather than
 * silently dropped. Each of those is a test here.
 *
 * <p>The metadata provider is not configured in tests, so matching falls to
 * the local catalogue -- which is the interesting path anyway, and the one a
 * returning user is on.
 */
@SpringBootTest
@Testcontainers
@Import(PostgresTestConfig.class)
class ImportIntegrationTest {

    @Autowired
    private ImportService imports;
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
    private ListStore lists;
    @Autowired
    private WatchlistService watchlist;
    @Autowired
    private JdbcTemplate jdbc;

    private AppUser user;
    private Title film;
    private Title series;
    private Episode ozymandias;

    /**
     * Names are unique per test.
     *
     * <p>Not decoration: the suite can run against a database that already
     * holds rows from earlier runs, and a second title called "Fargo" makes
     * every match in this class ambiguous -- which is correct behaviour, and
     * would look like a matching bug.
     */
    private String filmName;
    private String seriesName;

    @BeforeEach
    void setUp() {
        // Not the clock: it goes into an IMDb id, a column of sixteen
        // characters, and nanoTime outgrows that on a machine up for long.
        long seed = TestIds.next();
        user = users.save(new AppUser("importer-" + seed + "@example.com", "Importer"));
        filmName = "Fargo " + seed;
        seriesName = "Breaking Bad " + seed;

        film = new Title(TestIds.next(), TitleType.MOVIE, filmName);
        // Unique across runs: the suite may share a database, and imdb_id is unique.
        film.setImdbId("tt" + seed);
        film.setReleaseDate(LocalDate.of(1996, 4, 5));
        film.setRuntimeMinutes(98);
        film = titles.save(film);

        series = new Title(TestIds.next(), TitleType.TV_SERIES, seriesName);
        series = titles.save(series);
        Season season = seasons.save(new Season(series, 5));
        Episode episode = new Episode(season, 14);
        episode.setName("Ozymandias");
        episode.setAirDate(LocalDate.of(2013, 9, 15));
        ozymandias = episodes.save(episode);
    }

    /** This user's watch events; a shared database makes a global count meaningless. */
    private long eventCount() {
        return watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 50)).getTotalElements();
    }

    private List<MatchedRow> accepted(ImportService.Preview preview) {
        return preview.rows().stream().filter(r -> r.status() == MatchStatus.MATCHED).toList();
    }

    @Test
    @DisplayName("a preview writes nothing at all")
    void previewIsReadOnly() {
        String csv = "title,year,type,watched_at\n" + filmName + ",1996,movie,2024-01-15\n";

        ImportService.Preview preview = imports.preview(user, csv, 0);

        assertThat(preview.rows()).singleElement()
                .satisfies(row -> {
                    assertThat(row.status()).isEqualTo(MatchStatus.MATCHED);
                    assertThat(row.titleName()).isEqualTo(filmName);
                });
        assertThat(eventCount()).isZero();
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isEmpty();
    }

    @Test
    @DisplayName("a row with a day still to come is reported and leaves nothing behind")
    void dayStillToComeIsNotWritten() {
        ImportRow row = new ImportRow("csv:1", filmName, 1996, null, null, null, null, null,
                LocalDate.now(ZoneOffset.UTC).plusDays(2), new BigDecimal("8.0"));

        ImportService.Result result = imports.commit(user,
                List.of(MatchedRow.matched(row, film.getId(), filmName, null, null, null)));

        assertThat(result.imported()).isZero();
        assertThat(result.failed()).isOne();
        assertThat(result.problems()).anyMatch(problem -> problem.contains(filmName));
        assertThat(eventCount()).isZero();
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isEmpty();
    }

    @Test
    @DisplayName("a day still to come does not matter where another source has the viewing")
    void dayStillToComeOfAHeldViewingIsSkipped() {
        ImportRow first = new ImportRow("letterboxd:1", filmName, 1996, null, null, null, null, null,
                LocalDate.of(2024, 1, 15), null);
        ImportRow again = new ImportRow("csv:1", filmName, 1996, null, null, null, null, null,
                LocalDate.now(ZoneOffset.UTC).plusDays(2), new BigDecimal("8.0"));
        imports.commit(user, List.of(MatchedRow.matched(first, film.getId(), filmName, null, null, null)));

        ImportService.Result result = imports.commit(user,
                List.of(MatchedRow.matched(again, film.getId(), filmName, null, null, null)));

        assertThat(result.skipped()).isOne();
        assertThat(result.problems()).isEmpty();
        assertThat(eventCount()).isOne();
    }

    @Test
    @DisplayName("committing writes the watch, the library entry and the date from the file")
    void commitWritesTheHistory() {
        String csv = "title,year,type,watched_at\n" + filmName + ",1996,movie,2024-01-15\n";
        ImportService.Preview preview = imports.preview(user, csv, 0);

        ImportService.Result result = imports.commit(user, accepted(preview));

        assertThat(result.imported()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isPresent();

        var events = watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(events.getContent()).singleElement().satisfies(event -> {
            assertThat(event.getTitle().getId()).isEqualTo(film.getId());
            // Midday, not midnight: a date imported as midnight UTC lands on
            // the previous evening for everybody west of Greenwich.
            assertThat(event.getWatchedAt().toString()).startsWith("2024-01-15T12:00");
        });
    }

    @Test
    @DisplayName("running the same import twice duplicates nothing")
    void reimportIsIdempotent() {
        String csv = "title,year,type,watched_at\n" + filmName + ",1996,movie,2024-01-15\n";

        imports.commit(user, accepted(imports.preview(user, csv, 0)));
        ImportService.Result second = imports.commit(user, accepted(imports.preview(user, csv, 0)));

        assertThat(second.imported()).isZero();
        assertThat(second.skipped()).isEqualTo(1);
        assertThat(eventCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("what the person unwatched stays so when the file comes again; a later viewing counts (#479)")
    void reimportLeavesTheUnwatchedAlone() {
        String dated = "Title,Date\n\"" + seriesName + ": Season 5: Ozymandias\",9/16/13\n";
        String undated = "title,year,type\n" + filmName + ",1996,movie\n";
        imports.commit(user, accepted(imports.preview(user, dated, 0)));
        imports.commit(user, accepted(imports.preview(user, undated, 0)));
        assertThat(eventCount()).isEqualTo(2);
        watchlist.unmarkEpisode(user.getId(), ozymandias.getId());
        watchlist.deleteWatchEvent(user.getId(), watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 1)).getContent().getFirst().getId());
        // As if removed last week: only then is "today", which a row without
        // a date is filed under, after it.
        jdbc.update("update unwatched_mark set unwatched_at = now() - interval '7 days' where user_id = ?", user.getId());

        ImportService.Result again = imports.commit(user, accepted(imports.preview(user, dated, 0)));
        ImportService.Result undatedAgain = imports.commit(user, accepted(imports.preview(user, undated, 0)));

        assertThat(again.imported()).isZero();
        assertThat(again.failed()).isZero();
        assertThat(undatedAgain.imported()).isZero();
        assertThat(eventCount()).isZero();

        String yesterday = LocalDate.now().minusDays(1).toString();
        ImportService.Result later = imports.commit(user, accepted(imports.preview(user,
                "title,year,type,watched_at\n" + filmName + ",1996,movie," + yesterday + "\n", 0)));
        assertThat(later.imported()).isEqualTo(1);
    }

    @Test
    @DisplayName("one of two viewings that was deleted does not come back with the file (#479)")
    void oneDeletedViewingStaysDeleted() {
        String csv = "title,year,type,watched_at\n"
                + filmName + ",1996,movie,2024-01-15\n" + filmName + ",1996,movie,2025-02-20\n";
        imports.commit(user, accepted(imports.preview(user, csv, 0)));
        assertThat(eventCount()).isEqualTo(2);
        watchlist.deleteWatchEvent(user.getId(), watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 1)).getContent().getFirst().getId());

        imports.commit(user, accepted(imports.preview(user, csv, 0)));

        assertThat(eventCount()).isEqualTo(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId()).orElseThrow().getStatus())
                .isEqualTo(WatchStatus.COMPLETED);
    }

    @Test
    @DisplayName("an episode or film that is Watched again after it was unwatched takes its day from the file (#479)")
    void watchedAgainTakesTheDay() {
        String csv = "title,year,type,watched_at,season,episode\n"
                + filmName + ",1996,movie,2024-01-15,,\n" + seriesName + ",,series,2024-01-16,5,14\n";
        watchlist.logEpisodeWatched(user.getId(), ozymandias.getId(), null, null);
        watchlist.logMovieWatched(user.getId(), film.getId(), null, null);
        watchlist.unmarkEpisode(user.getId(), ozymandias.getId());
        watchlist.deleteWatchEvent(user.getId(), watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 1)).getContent().getFirst().getId());
        for (Title title : List.of(series, film)) {
            watchlist.markWatched(user.getId(),
                    items.findByUserIdAndTitleId(user.getId(), title.getId()).orElseThrow().getId());
        }
        assertThat(eventCount()).isZero();

        // One without a date has no day to give.
        imports.commit(user, accepted(imports.preview(user, "title,year,type\n" + filmName + ",1996,movie\n", 0)));
        assertThat(eventCount()).isZero();

        List<MatchedRow> rows = accepted(imports.preview(user, csv, 0));
        assertThat(rows).hasSize(2);
        imports.commit(user, rows);

        assertThat(watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 5)).getContent())
                .extracting(event -> event.getWatchedAt().toString().substring(0, 10))
                .containsExactly("2024-01-16", "2024-01-15");
    }

    @Test
    @DisplayName("a second run says how many rows it already has, before writing anything")
    void previewCountsWhatIsAlreadyImported() {
        String csv = "title,year,type,watched_at\n" + filmName + ",1996,movie,2024-01-15\n";
        imports.commit(user, accepted(imports.preview(user, csv, 0)));

        assertThat(imports.preview(user, csv, 0).alreadyImported()).isEqualTo(1);
    }

    @Test
    @DisplayName("a Netflix episode is matched by name, and recorded against the episode")
    void netflixEpisodeByName() {
        String csv = "Title,Date\n\"" + seriesName + ": Season 5: Ozymandias\",9/16/13\n";

        ImportService.Preview preview = imports.preview(user, csv, 0);

        assertThat(preview.rows()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.MATCHED);
            assertThat(row.episodeId()).isEqualTo(ozymandias.getId());
            assertThat(row.episodeCode()).isEqualTo("S05E14");
        });

        imports.commit(user, accepted(preview));

        var events = watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(events.getContent()).singleElement()
                .satisfies(event -> assertThat(event.getEpisode().getId()).isEqualTo(ozymandias.getId()));
    }

    @Test
    @DisplayName("a title nobody has heard of is reported, not dropped")
    void unmatchedIsReported() {
        String csv = "title,year,type,watched_at\nA Film That Does Not Exist,1999,movie,2024-01-15\n";

        ImportService.Preview preview = imports.preview(user, csv, 0);

        assertThat(preview.rows()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED);
            assertThat(row.note()).isEqualTo("\"A Film That Does Not Exist\" is not in your catalogue, "
                    + "and this import was not allowed to search for it.");
        });
    }

    @Test
    @DisplayName("a note names a title by its first 80 characters, and the rows of one title that wait share a note")
    void notesQuoteTheStartOfAName() {
        String name = "A Series That Does Not Exist " + "n".repeat(100);
        String csv = "title,year,type,season,episode,watched_at\n"
                + name + ",1999,tv,1,1,2024-01-15\n"
                + name + ",1999,tv,1,2,2024-01-16\n";

        List<MatchedRow> rows = imports.preview(user, csv, 0).rows();

        assertThat(rows).hasSize(2).allSatisfy(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED);
            assertThat(row.note()).startsWith("\"" + name.substring(0, 80) + "…\" is not in your catalogue");
        });
        assertThat(rows.getLast().note()).isSameAs(rows.getFirst().note());
    }

    @Test
    @DisplayName("and an episode by the first 80 of its name")
    void notesQuoteTheStartOfAnEpisodeName() {
        // Two episodes of one name in a season: which of them a row means is not known.
        String name = "An Episode In Two Parts " + "n".repeat(100);
        Season season = seasons.findByTitleIdAndSeasonNumber(series.getId(), 5).orElseThrow();
        for (int number : new int[] {15, 16}) {
            Episode part = new Episode(season, number);
            part.setName(name);
            episodes.save(part);
        }
        String csv = "Title,Date\n\"" + seriesName + ": Season 5: " + name + "\",9/16/13\n";

        assertThat(imports.preview(user, csv, 1).rows()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED);
            assertThat(row.note())
                    .isEqualTo("Season 5 has more than one episode called \"" + name.substring(0, 80) + "…\".");
        });
    }

    @Test
    @DisplayName("an episode the catalogue does not hold is reported against its series")
    void unmatchedEpisodeNamesTheSeries() {
        String csv = "Title,Date\n\"" + seriesName + ": Season 5: An Episode That Never Aired\",9/16/13\n";

        assertThat(imports.preview(user, csv, 0).rows()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED);
            assertThat(row.note()).contains(seriesName);
        });
    }

    @Test
    @DisplayName("an episode the series does not have is named by season and episode, in that order")
    void unmatchedEpisodeNumber() {
        // Its episodes were fetched just now, so there is nothing left to ask for.
        series.setDetailFetchedAt(java.time.Instant.now());
        titles.save(series);
        String csv = "title,type,season,episode,watched_at\n" + seriesName + ",tv,5,1200,2024-01-15\n";

        assertThat(imports.preview(user, csv, 0).rows()).singleElement().satisfies(row ->
                assertThat(row.note()).startsWith("Found " + seriesName + ", but it has no season 5 episode 1200."));
    }

    @Test
    @DisplayName("an IMDb export warns that its dates are rating dates")
    void imdbWarning() {
        String csv = """
                Const,Title,Title Type,Year,Your Rating,Date Rated
                tt0116282,%s,Movie,1996,9,2021-03-04
                """.formatted(filmName);

        assertThat(imports.preview(user, csv, 0).warnings())
                .anySatisfy(warning -> assertThat(warning).contains("rated"));
    }

    @Test
    @DisplayName("an unreadable file imports nothing and says why")
    void unknownFormat() {
        ImportService.Preview preview = imports.preview(user, "Foo,Bar\n1,2\n", 0);

        assertThat(preview.rows()).isEmpty();
        assertThat(preview.problems()).isNotEmpty();
        assertThat(eventCount()).isZero();
    }

    @Test
    @DisplayName("an episode is rejected when it does not belong to the title it came with")
    void mismatchedTitleAndEpisodeIsRejected() {
        // The two ids arrive from the client independently. Writing the pair
        // unchecked would put the film in the library and the watch event on
        // an episode of an unrelated series, advancing that series' progress.
        MatchedRow crossed = MatchedRow.matched(
                new com.dhuelin.dev.watchguru.imports.domain.ImportRow(
                        "crossed", filmName, null, null, null, null, null, null, null, null),
                film.getId(), filmName, ozymandias.getId(), "S05E14", null);

        ImportService.Result result = imports.commit(user, List.of(crossed));

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.imported()).isZero();
        assertThat(eventCount()).isZero();
    }

    @Test
    @DisplayName("an imported date lands on that date where the user is, not where the server is")
    void importedDatesUseTheUsersZone() {
        // Noon UTC is already the next day at UTC+13, so a row dated the 15th
        // would show as the 16th for a user in Auckland.
        user.setTimeZone("Pacific/Auckland");
        user = users.save(user);

        String csv = "title,year,type,watched_at\n" + filmName + ",1996,movie,2024-01-15\n";
        imports.commit(user, accepted(imports.preview(user, csv, 0)));

        var events = watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(events.getContent()).singleElement().satisfies(event ->
                assertThat(event.getWatchedAt().atZone(java.time.ZoneId.of("Pacific/Auckland")).toLocalDate())
                        .isEqualTo(java.time.LocalDate.of(2024, 1, 15)));
    }

    @Test
    @DisplayName("a rating from the file lands on the library item")
    void ratingsAreImported() {
        String csv = "title,year,type,watched_at,rating\n" + filmName + ",1996,movie,2024-01-15,8.5\n";

        imports.commit(user, accepted(imports.preview(user, csv, 0)));

        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId()))
                .get()
                .satisfies(item -> assertThat(item.getUserRating()).isEqualByComparingTo("8.5"));
    }

    @Test
    @DisplayName("an imported rating never overwrites one the user typed")
    void ratingsDoNotClobberTheUsersOwn() {
        String csv = "title,year,type,watched_at,rating\n" + filmName + ",1996,movie,2024-01-15,8.5\n";
        imports.commit(user, accepted(imports.preview(user, csv, 0)));

        var item = items.findByUserIdAndTitleId(user.getId(), film.getId()).orElseThrow();
        item.setUserRating(new java.math.BigDecimal("10.0"));
        items.save(item);

        String second = "title,year,type,watched_at,rating\n" + filmName + ",1996,movie,2024-02-20,3\n";
        imports.commit(user, accepted(imports.preview(user, second, 0)));

        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId()))
                .get()
                .satisfies(saved -> assertThat(saved.getUserRating()).isEqualByComparingTo("10.0"));
    }

    @Test
    @DisplayName("an episode row whose episode was never found leaves the library alone")
    void unresolvedEpisodeRowWritesNothing() {
        // It used to create the library entry and apply the rating on its way
        // to reporting the row as skipped, so a row the summary said was not
        // imported had still changed the library.
        MatchedRow unresolved = MatchedRow.matched(
                new com.dhuelin.dev.watchguru.imports.domain.ImportRow(
                        "unresolved", seriesName, null, null, null, 5, null, "An Episode", null,
                        new java.math.BigDecimal("9")),
                series.getId(), seriesName, null, null, null);

        ImportService.Result result = imports.commit(user, List.of(unresolved));

        assertThat(result.imported()).isZero();
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isEmpty();
        assertThat(eventCount()).isZero();
    }

    /** A second series of the same name, so that the file cannot say which it means. */
    private void namesake() {
        Title other = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, seriesName));
        seasons.save(new Season(other, 1));
    }

    /** The row as an app sends it back, after its user picked the series. */
    private MatchedRow picked(MatchedRow row, Title title) {
        return MatchedRow.matched(row.row(), title.getId(), seriesName, null, null, null);
    }

    @Test
    @DisplayName("an episode whose series the user picked is recorded as that episode (#445)")
    void pickedSeriesGetsItsEpisode() {
        namesake();
        String csv = "Title,Date\n\"" + seriesName + ": Season 5: Ozymandias\",\"1/15/24\"\n";
        MatchedRow row = imports.preview(user, csv, 0).rows().getFirst();
        assertThat(row.status()).isEqualTo(MatchStatus.AMBIGUOUS);

        ImportService.Result result = imports.commit(user, List.of(picked(row, series)));

        assertThat(result.imported()).isEqualTo(1);
        assertThat(watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 5)).getContent())
                .singleElement()
                .satisfies(event -> assertThat(event.getEpisode().getId()).isEqualTo(ozymandias.getId()));
    }

    @Test
    @DisplayName("an episode the picked series does not have is skipped, and the summary says why once")
    void pickedSeriesWithoutTheEpisode() {
        namesake();
        String csv = "title,type,season,episode,watched_at\n"
                + seriesName + ",series,5,15,2024-01-15\n" + seriesName + ",series,5,16,2024-01-16\n";
        List<MatchedRow> rows = imports.preview(user, csv, 0).rows().stream().map(r -> picked(r, series)).toList();

        ImportService.Result result = imports.commit(user, rows);

        assertThat(result.imported()).isZero();
        assertThat(result.skipped()).isEqualTo(2);
        assertThat(result.problems()).singleElement().asString().contains(seriesName);
        assertThat(eventCount()).isZero();
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isEmpty();
    }

    @Test
    @DisplayName("a rating of a whole series files it as Watched with its rating, and records no viewing")
    void wholeSeriesIsNoFilm() {
        MatchedRow rated = MatchedRow.matched(
                new com.dhuelin.dev.watchguru.imports.domain.ImportRow(
                        "imdb:series", seriesName, null, null, null, null, null, null, null,
                        new java.math.BigDecimal("9")),
                series.getId(), seriesName, null, null, null);

        assertThat(imports.commit(user, List.of(rated)).imported()).isEqualTo(1);
        assertThat(imports.commit(user, List.of(rated)).skipped()).isEqualTo(1);

        assertThat(eventCount()).isZero();
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).get().satisfies(item -> {
            assertThat(item.getStatus()).isEqualTo(com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.COMPLETED);
            assertThat(item.getUserRating()).isEqualByComparingTo("9");
        });
    }

    @Test
    @DisplayName("a rated series moves on from the Watchlist, and one taken out of the library stays out")
    void wholeSeriesInAndOutOfTheLibrary() {
        MatchedRow rated = MatchedRow.matched(
                new com.dhuelin.dev.watchguru.imports.domain.ImportRow(
                        "imdb:series", seriesName, null, null, null, null, null, null, null,
                        new java.math.BigDecimal("9")),
                series.getId(), seriesName, null, null, null);
        items.save(new com.dhuelin.dev.watchguru.tracking.domain.WatchlistItem(user, series,
                com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.WATCHLIST));

        assertThat(imports.commit(user, List.of(rated)).imported()).isEqualTo(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).get()
                .extracting(item -> item.getStatus())
                .isEqualTo(com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.COMPLETED);

        // Put back by hand, it stays where it was put.
        var item = items.findByUserIdAndTitleId(user.getId(), series.getId()).orElseThrow();
        item.transitionTo(com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.WATCHLIST);
        items.save(item);
        assertThat(imports.commit(user, List.of(rated)).skipped()).isEqualTo(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).get()
                .extracting(found -> found.getStatus())
                .isEqualTo(com.dhuelin.dev.watchguru.tracking.domain.WatchStatus.WATCHLIST);

        String csv = "Title,Date\n\"" + seriesName + ": Season 5: Ozymandias\",9/16/13\n";
        imports.commit(user, accepted(imports.preview(user, csv, 0)));
        items.delete(items.findByUserIdAndTitleId(user.getId(), series.getId()).orElseThrow());

        assertThat(imports.commit(user, List.of(rated)).skipped()).isEqualTo(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isEmpty();
    }

    @Test
    @DisplayName("a row that names a season and no episode is named in the summary, and changes nothing")
    void seasonAlone() {
        String csv = "title,type,season,watched_at\n" + seriesName + ",series,5,2024-01-15\n";

        ImportService.Result result = imports.commit(user, accepted(imports.preview(user, csv, 0)));

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.problems().getFirst()).contains(seriesName);
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isEmpty();
    }

    @Test
    @DisplayName("a Netflix episode from an app that does not send the episode back changes nothing")
    void netflixRowWithoutItsEpisode() {
        MatchedRow bare = MatchedRow.matched(
                new com.dhuelin.dev.watchguru.imports.domain.ImportRow(
                        "netflix:x@2024-01-15", seriesName, null, null, null, null, null, null,
                        LocalDate.of(2024, 1, 15), null),
                series.getId(), seriesName, null, null, null);

        assertThat(imports.commit(user, List.of(bare)).skipped()).isEqualTo(1);

        assertThat(eventCount()).isZero();
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isEmpty();
    }

    @Test
    @DisplayName("a row with no date is watched today, where the user is, at the same hour as the rest")
    void undatedRowsUseTheUsersToday() {
        // Left to WatchlistService the fallback is the current instant, which
        // is a different day across a date boundary and a different time of
        // day from every dated row in the same file.
        user.setTimeZone("Pacific/Auckland");
        user = users.save(user);

        String csv = "title,year,type\n" + filmName + ",1996,movie\n";
        imports.commit(user, accepted(imports.preview(user, csv, 0)));

        var events = watchEvents.findByUserIdOrderByWatchedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(events.getContent()).singleElement().satisfies(event -> {
            var local = event.getWatchedAt().atZone(java.time.ZoneId.of("Pacific/Auckland"));
            assertThat(local.toLocalDate())
                    .isEqualTo(java.time.LocalDate.now(java.time.ZoneId.of("Pacific/Auckland")));
            assertThat(local.getHour()).isEqualTo(12);
        });
    }

    @Test
    @DisplayName("a local title whose year disagrees is not the title in the file")
    void yearMustAgreeEvenForASoleCandidate() {
        // The catalogue holds one Fargo, from 1996. A row for the 2019 one is
        // a different film, and matching it to the only candidate on the shelf
        // is how a remake ends up in somebody's history.
        String csv = "title,year,type,watched_at\n" + filmName + ",2019,movie,2024-01-15\n";

        assertThat(imports.preview(user, csv, 0).rows()).singleElement()
                .satisfies(row -> assertThat(row.status()).isEqualTo(MatchStatus.UNMATCHED));
    }

    @Test
    @DisplayName("only the rows the user sent are written, whatever the preview matched")
    void commitWritesOnlyWhatWasAccepted() {
        String csv = """
                title,year,type,watched_at
                %s,1996,movie,2024-01-15
                %s,2008,series,2024-01-16
                """.formatted(filmName, seriesName);
        ImportService.Preview preview = imports.preview(user, csv, 0);
        assertThat(accepted(preview)).hasSize(2);

        // The user unticked the series.
        List<MatchedRow> chosen = accepted(preview).stream()
                .filter(row -> row.titleId().equals(film.getId()))
                .toList();

        ImportService.Result result = imports.commit(user, chosen);

        assertThat(result.imported()).isEqualTo(1);
        assertThat(items.findByUserIdAndTitleId(user.getId(), series.getId())).isEmpty();
    }

    @Test
    @DisplayName("a list import fills a list of that name, once, and records no viewing (#256)")
    void listImport() {
        String text = """
                Letterboxd list export v7
                Date,Name,Tags,URL,Description
                2024-12-30,Favourites %1$s,,https://boxd.it/l,

                Position,Name,Year,URL,Description
                1,%2$s,1996,https://boxd.it/f,
                """.formatted(filmName, filmName);
        ImportService.Preview preview = imports.start(user, ImportParser.parse(text, "favourites.csv"), 0, null, false);
        assertThat(accepted(preview)).hasSize(1);

        ImportService.Result first = imports.commit(user, accepted(preview));
        ImportService.Result second = imports.commit(user, accepted(preview));

        assertThat(first.imported()).isEqualTo(1);
        assertThat(second.imported()).isZero();
        long listId = lists.idByName(user.getId(), "Favourites " + filmName).orElseThrow();
        assertThat(lists.items(listId)).extracting(ListStore.ListItem::titleId).containsExactly(film.getId());
        assertThat(lists.count(user.getId())).isEqualTo(1);
        assertThat(eventCount()).isZero();
        assertThat(items.findByUserIdAndTitleId(user.getId(), film.getId())).isEmpty();
    }
}
