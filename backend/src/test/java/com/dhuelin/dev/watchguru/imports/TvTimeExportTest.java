package com.dhuelin.dev.watchguru.imports;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.imports.domain.ImportSource;
import com.dhuelin.dev.watchguru.imports.service.ImportParser;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * TV Time's own export: a ZIP of CSV files (#421).
 *
 * <p>The files here are made up, in the shape that people who built importers
 * for the export, or took their own apart, describe (docs/IMPORT.md names
 * them). No real export was at hand when this was written. The tables come
 * with more columns than a row of theirs uses, each with some of the other's,
 * since that is how a table written out whole looks.
 */
class TvTimeExportTest {

    private static final String V2 = "key,created_at,updated_at,series_name,s_id,is_followed,is_for_later,"
            + "is_archived,most_recent_ep_watched,season_number,episode_number,ep_id,is_special,movie_name,uuid,"
            + "series_follow_count,ep_watch_count\n";

    private static final String FILMS = "type,entity_type,uuid,movie_name,release_date,runtime,rewatch_count,"
            + "created_at,updated_at,series_name,season_number,episode_number\n";

    private static final String SEEN = "episode_season_number,episode_number,user_id,episode_id,created_at,"
            + "updated_at,tv_show_name\n";

    /** One row of a table: cells by the name of their column, a later one in place of an earlier. */
    private static String line(String header, String... cells) {
        List<String> names = List.of(header.strip().split(","));
        String[] row = new String[names.size()];
        Arrays.fill(row, "");
        for (int i = 0; i < cells.length; i += 2) {
            int at = names.indexOf(cells[i]);
            assertThat(at).as("column %s", cells[i]).isNotNegative();
            String cell = cells[i + 1];
            row[at] = cell.contains(",") || cell.contains("\"") ? "\"" + cell.replace("\"", "\"\"") + "\"" : cell;
        }
        return String.join(",", row) + "\n";
    }

    private static String[] and(String[] first, String... more) {
        List<String> all = new ArrayList<>(List.of(first));
        all.addAll(List.of(more));
        return all.toArray(String[]::new);
    }

    /** A series on the account: followed, not for later, not put aside, unless said otherwise. */
    private static String show(String name, String tvdb, String... more) {
        return line(V2, and(new String[] {"key", "user-series-" + Integer.toHexString(name.hashCode()),
                "series_name", name, "s_id", tvdb, "is_followed", "true", "is_for_later", "false",
                "is_archived", "false"}, more));
    }

    private static String episode(String name, String tvdb, int season, int number, String id, String at,
                                  String... more) {
        return line(V2, and(new String[] {"key",
                "watch-episode-" + Integer.toHexString((name + season + "x" + number).hashCode()) + "-0",
                "series_name", name, "s_id", tvdb, "season_number", String.valueOf(season),
                "episode_number", String.valueOf(number), "ep_id", id, "is_special", "false",
                "created_at", at, "updated_at", at}, more));
    }

    private static String film(String type, String uuid, String name, String released, String at, String... more) {
        return line(FILMS, and(new String[] {"type", type, "entity_type", "movie", "uuid", uuid, "movie_name", name,
                "release_date", released, "created_at", at, "updated_at", at}, more));
    }

    private static String seen(String name, int season, int number, String id, String at) {
        return line(SEEN, "tv_show_name", name, "episode_season_number", String.valueOf(season),
                "episode_number", String.valueOf(number), "user_id", "42", "episode_id", id,
                "created_at", at, "updated_at", at);
    }

    /** Two series, one of them only on the list, and one put aside. */
    private static final String SERIES_FILE = V2
            + line(V2, "key", "tracking-stats", "series_follow_count", "3", "ep_watch_count", "3")
            + show("Final Space", "332353", "most_recent_ep_watched",
                    "map[ep_id:6.537947e+06 ep_no:2 s_no:1 uuid:0b7f watch_date:1.632318507e+15]")
            + episode("Final Space", "332353", 1, 1, "6218771", "2021-09-22 13:48:27")
            // The id as the export writes a large number, and touched again later.
            + episode("Final Space", "332353", 1, 2, "6.537947e+06", "2021-09-22 13:48:27",
                    "updated_at", "2021-10-02 08:00:00")
            + episode("Final Space", "332353", 0, 1, "6492985", "2021-09-23 10:00:00", "is_special", "true")
            + show("Date A Live", "264663", "is_for_later", "true")
            + show("Given Up, Quickly", "555", "is_archived", "true", "most_recent_ep_watched", "map[]");

    /** A film watched twice, one to watch, one only followed, and a record of another kind. */
    private static final String FILMS_FILE = FILMS
            + line(FILMS, "runtime", "123456")
            + film("follow", "ffc9cb1e", "Jurassic Park III", "2001-07-18 00:00:00", "2021-09-25 12:27:15")
            + film("watch", "ffc9cb1e", "Jurassic Park III", "2001-07-18 00:00:00", "2021-09-25 12:27:15",
                    "runtime", "5520", "rewatch_count", "1", "updated_at", "2023-02-01 20:00:00")
            + film("follow", "fc6f2a04", "The Wild Robot", "2024-09-12 00:00:00", "2024-10-01 09:00:00")
            + film("towatch", "fc6f2a04", "The Wild Robot", "2024-09-12 00:00:00", "2024-10-01 09:00:00")
            + film("follow", "aa11bb22", "Heat", "1995-12-15 00:00:00", "2022-05-05 09:00:00")
            + film("follow", "cc33dd44", "Not A Film", "2010-01-01 00:00:00", "2022-05-05 09:00:00",
                    "entity_type", "series");

    /** The same episodes once more, as the older list has them. */
    private static final String SEEN_FILE = SEEN
            + seen("Final Space", 1, 1, "6218771", "2021-09-22 13:48:27")
            + seen("Final Space", 1, 2, "6537947", "2021-09-22 13:48:27")
            + seen("Final Space", 0, 1, "6492985", "2021-09-23 10:00:00");

    private static byte[] zip(Map<String, String> files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                out.putNextEntry(new ZipEntry(file.getKey()));
                out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static Map<String, String> files(String... namesAndTexts) {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < namesAndTexts.length; i += 2) {
            files.put(namesAndTexts[i], namesAndTexts[i + 1]);
        }
        return files;
    }

    private static List<ImportRow> named(ImportParser.Parsed parsed, String title) {
        return parsed.rows().stream().filter(row -> row.titleText().equals(title)).toList();
    }

    private static ImportParser.Parsed series(String... rows) {
        return ImportParser.parse(V2 + String.join("", rows), "tracking-prod-records-v2.csv");
    }

    @Test
    @DisplayName("the ZIP as it was downloaded: episodes, films and what was only on the list")
    void exportZip() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "profile.csv", "email,name\nsomebody@example.com,Somebody\n",
                "tracking-prod-records-v2.csv", SERIES_FILE,
                "tracking-prod-records.csv", FILMS_FILE,
                "seen_episode_latest.csv", SEEN_FILE)));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.problems()).isEmpty();

        // Two regular episodes; the special is counted, not imported.
        List<ImportRow> finalSpace = named(parsed, "Final Space");
        assertThat(finalSpace).extracting(ImportRow::seasonNumber, ImportRow::episodeNumber)
                .containsExactly(Tuple.tuple(1, 1), Tuple.tuple(1, 2));
        assertThat(finalSpace).allSatisfy(row -> {
            assertThat(row.titleType()).isEqualTo(TitleType.TV_SERIES);
            assertThat(row.tvdbId()).isEqualTo(332353L);
            assertThat(row.isEpisode()).isTrue();
            // The earlier of the two times a row carries.
            assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2021, 9, 22));
        });
        // The reference TV Time Out's file gives the same episode, so one
        // imported from both is one viewing.
        assertThat(finalSpace).extracting(ImportRow::sourceRef)
                .containsExactly("tvtime:episode:6218771", "tvtime:episode:6537947");

        assertThat(named(parsed, "Date A Live")).singleElement().satisfies(row -> {
            assertThat(row.isWatchlistOnly()).isTrue();
            assertThat(row.tvdbId()).isEqualTo(264663L);
            assertThat(row.sourceRef()).isEqualTo("watchlist:tvtime:series:tvdb264663");
        });
        // Put aside with nothing watched: neither a viewing nor a wish.
        assertThat(named(parsed, "Given Up, Quickly")).isEmpty();

        assertThat(named(parsed, "Jurassic Park III")).singleElement().satisfies(row -> {
            assertThat(row.titleType()).isEqualTo(TitleType.MOVIE);
            assertThat(row.year()).isEqualTo(2001);
            assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2021, 9, 25));
            assertThat(row.isWatchlistOnly()).isFalse();
            assertThat(row.sourceRef()).isEqualTo("tvtime:movie:ffc9cb1e");
        });
        assertThat(named(parsed, "The Wild Robot")).singleElement().satisfies(row -> {
            assertThat(row.isWatchlistOnly()).isTrue();
            assertThat(row.year()).isEqualTo(2024);
            assertThat(row.watchedAt()).isNull();
        });
        assertThat(named(parsed, "Heat")).singleElement()
                .satisfies(row -> assertThat(row.isWatchlistOnly()).isTrue());
        assertThat(named(parsed, "Not A Film")).isEmpty();

        assertThat(parsed.rows()).hasSize(6);
        assertThat(parsed.rows().stream().map(ImportRow::sourceRef).distinct()).hasSize(6);
        assertThat(parsed.notes())
                .anyMatch(note -> note.startsWith("3 title(s) you had not watched yet"))
                // In both lists of episodes, and one special all the same.
                .anyMatch(note -> note.startsWith("1 watched special(s)"))
                .anyMatch(note -> note.startsWith("1 title(s) or episode(s) were rewatched"))
                .anyMatch(note -> note.startsWith("1 series you had put aside"))
                .anyMatch(note -> note.contains("matched by name and year"))
                .contains("1 row(s) of a kind this import does not know are left out (entity_type series).")
                .noneMatch(note -> note.contains("no TheTVDB id"))
                .noneMatch(note -> note.contains("removed from your TV Time list"))
                .noneMatch(note -> note.contains("written in a way"))
                // The list of seen episodes holds the same ones again. That
                // is not a file listing an episode twice.
                .noneMatch(note -> note.contains("appear twice"));
        assertThat(parsed.notes().getLast()).startsWith("Favourites");
    }

    @Test
    @DisplayName("an export unpacked and zipped again, inside a folder, still reads")
    void inAFolder() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "gdpr-data/Tracking-Prod-Records-V2.csv", SERIES_FILE,
                "gdpr-data/old/tracking-prod-records-v2.csv", V2)));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(named(parsed, "Final Space")).hasSize(2);
    }

    @Test
    @DisplayName("one CSV out of the ZIP, picked on its own, is read as what it is")
    void oneFileOnItsOwn() {
        ImportParser.Parsed byName = ImportParser.parse(SERIES_FILE, "C:\\Downloads\\Tracking-Prod-Records-V2.csv");
        assertThat(byName.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(byName.rows()).hasSize(3);

        // Under another name, by its columns. It has the films' columns too:
        // its rows say which of the two tables it is.
        ImportParser.Parsed series = ImportParser.parse(SERIES_FILE, "export (1).csv");
        assertThat(series.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(series.rows()).hasSize(3);
        assertThat(named(series, "Final Space")).hasSize(2);

        // The films' table has no key column, and the series' columns.
        ImportParser.Parsed films = ImportParser.parse(FILMS_FILE, "films.csv");
        assertThat(films.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(films.rows()).extracting(ImportRow::titleText)
                .containsExactly("Jurassic Park III", "The Wild Robot", "Heat");
        assertThat(films.rows()).allSatisfy(row -> assertThat(row.titleType()).isEqualTo(TitleType.MOVIE));

        // By its name, where its columns alone would not say.
        String bare = "series_name,season_number,episode_number\nFinal Space,1,1\n";
        assertThat(ImportParser.parse(bare, "tracking-prod-records-v2.csv").rows()).singleElement()
                .satisfies(row -> assertThat(row.isEpisode()).isTrue());
        assertThat(ImportParser.parse(bare, "something.csv").source()).isNotEqualTo(ImportSource.TV_TIME);

        // A column called series_name does not make a file TV Time's.
        assertThat(ImportParser.parse("series_name,title\nFinal Space,Heat\n", null).source())
                .isNotEqualTo(ImportSource.TV_TIME);
        assertThat(ImportParser.parse("movie_name,title\nHeat,Heat\n", null).source())
                .isNotEqualTo(ImportSource.TV_TIME);
    }

    @Test
    @DisplayName("the other names a column goes by, and a file without the key column")
    void otherColumnNames() {
        String csv = "series_name,series_id,s_no,ep_no,episode_id,updated_at\n"
                + "Final Space,332353,1,1,6218771,2021-09-22 13:48:27\n"
                + "Final Space,332353,1.0,2e+00,6537947,2021-09-22 13:48:27\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv, null);

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).extracting(ImportRow::seasonNumber, ImportRow::episodeNumber, ImportRow::sourceRef)
                .containsExactly(Tuple.tuple(1, 1, "tvtime:episode:6218771"),
                        Tuple.tuple(1, 2, "tvtime:episode:6537947"));
        assertThat(parsed.rows()).allSatisfy(row -> assertThat(row.tvdbId()).isEqualTo(332353L));
    }

    @Test
    @DisplayName("without the series file, the list of seen episodes is read, by name")
    void seenEpisodes() throws Exception {
        // Under the name it had in older exports.
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files("seen_episode_source.csv", SEEN_FILE)));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.rows()).hasSize(2).allSatisfy(row -> {
            assertThat(row.titleText()).isEqualTo("Final Space");
            assertThat(row.tvdbId()).isNull();
            assertThat(row.titleType()).isEqualTo(TitleType.TV_SERIES);
        });
        assertThat(parsed.rows()).extracting(ImportRow::sourceRef)
                .containsExactly("tvtime:episode:6218771", "tvtime:episode:6537947");
        assertThat(parsed.notes())
                .anyMatch(note -> note.startsWith("2 episode(s) or series carry no TheTVDB id"))
                .anyMatch(note -> note.startsWith("1 watched special(s)"));

        // Picked on its own, under any name, and listing an episode twice.
        ImportParser.Parsed alone = ImportParser.parse(
                SEEN_FILE + seen("Final Space", 1, 1, "6218771", "2021-09-22 13:48:27"), "episodes.csv");
        assertThat(alone.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(alone.rows()).hasSize(2);
        assertThat(alone.notes()).anyMatch(note -> note.startsWith("1 entr(ies) appear twice"));
    }

    @Test
    @DisplayName("an episode only the list of seen episodes has comes in, with its series' id from the series file")
    void seenEpisodesFillIn() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "tracking-prod-records-v2.csv", V2
                        + show("Final Space", "332353")
                        + episode("Final Space", "332353", 1, 1, "6218771", "2021-09-22 13:48:27")
                        + show("Only Seen", "777"),
                "seen_episode_latest.csv", SEEN
                        + seen("Final Space", 1, 1, "6218771", "2021-09-22 13:48:27")
                        // The same episode under another id: one episode all the same.
                        + seen("Final Space", 1, 1, "111", "2021-09-22 13:48:27")
                        // And the same id under another number.
                        + seen("Final Space", 9, 9, "6218771", "2021-09-22 13:48:27")
                        + seen("Final Space", 1, 3, "6600000", "2021-09-24 09:00:00")
                        + seen("only seen", 2, 5, "880", "2020-02-02 09:00:00")
                        + seen("Nowhere Else", 1, 1, "990", "2019-01-01 09:00:00"))));

        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows())
                .extracting(ImportRow::titleText, ImportRow::seasonNumber, ImportRow::episodeNumber,
                        ImportRow::tvdbId, ImportRow::sourceRef)
                .containsExactly(
                        Tuple.tuple("Final Space", 1, 1, 332353L, "tvtime:episode:6218771"),
                        Tuple.tuple("Final Space", 1, 3, 332353L, "tvtime:episode:6600000"),
                        Tuple.tuple("only seen", 2, 5, 777L, "tvtime:episode:880"),
                        Tuple.tuple("Nowhere Else", 1, 1, null, "tvtime:episode:990"));
        assertThat(parsed.rows().get(1).watchedAt()).isEqualTo(LocalDate.of(2021, 9, 24));
        assertThat(parsed.notes())
                .anyMatch(note -> note.startsWith("1 episode(s) or series carry no TheTVDB id"))
                // "Only Seen" was begun: it is not something still to watch.
                .noneMatch(note -> note.contains("not watched yet"))
                .noneMatch(note -> note.contains("appear twice"));
    }

    @Test
    @DisplayName("an episode row takes its series' id, or its name, from another row")
    void idAndNameFromAnotherRow() {
        ImportParser.Parsed parsed = series(
                show("Final Space", "332353"),
                episode("final space", "", 1, 1, "", "2021-09-22 13:48:27"),
                episode("", "332353", 1, 2, "6537947", "2021-09-22 13:48:27"),
                // No row names this one: the id is what it is matched by.
                episode("", "999", 1, 1, "9990", "2021-09-22 13:48:27"),
                episode("", "", 1, 1, "5", "2021-09-22 13:48:27"));

        assertThat(parsed.rows()).extracting(ImportRow::titleText, ImportRow::tvdbId, ImportRow::episodeNumber)
                .containsExactly(Tuple.tuple("final space", 332353L, 1), Tuple.tuple("Final Space", 332353L, 2),
                        Tuple.tuple("TheTVDB series 999", 999L, 1));
        // No id of its own: the reference is made of what it is.
        assertThat(parsed.rows().getFirst().sourceRef()).startsWith("tvtime:").doesNotContain("null")
                .doesNotContain("episode:");
        assertThat(parsed.problems())
                .containsExactly("Line 6: a watched episode without the name or the id of its series.");
        assertThat(parsed.notes()).noneMatch(note -> note.contains("no TheTVDB id"));
    }

    @Test
    @DisplayName("an episode watched again is one viewing, on the earlier day, whichever row comes first")
    void rewatchRows() {
        ImportParser.Parsed parsed = series(
                show("Final Space", "332353"),
                // Only its rewatch is listed.
                episode("Final Space", "332353", 1, 1, "6218771", "2022-01-05 20:00:00",
                        "key", "rewatch-episode-0b7f-0"),
                episode("Final Space", "332353", 1, 2, "6537947", "2021-09-22 13:48:27"),
                episode("Final Space", "332353", 1, 2, "6537947", "2023-01-01 20:00:00",
                        "key", "rewatch-episode-1c8a-0"),
                episode("Final Space", "332353", 1, 3, "6600000", "2021-01-01 20:00:00",
                        "key", "rewatch-episode-2d9b-0"),
                episode("Final Space", "332353", 1, 3, "6600000", "2020-05-05 20:00:00"),
                // Twice more.
                episode("Final Space", "332353", 1, 3, "6600000", "2022-02-02 20:00:00",
                        "key", "rewatch-episode-2d9b-1"));

        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).extracting(ImportRow::episodeNumber, ImportRow::watchedAt).containsExactly(
                Tuple.tuple(1, LocalDate.of(2022, 1, 5)),
                Tuple.tuple(2, LocalDate.of(2021, 9, 22)),
                Tuple.tuple(3, LocalDate.of(2020, 5, 5)));
        assertThat(parsed.notes())
                .anyMatch(note -> note.startsWith("3 title(s) or episode(s) were rewatched"))
                .noneMatch(note -> note.contains("appear twice"))
                .noneMatch(note -> note.contains("does not know"));
    }

    @Test
    @DisplayName("rows of a kind nobody described are counted by what they call themselves")
    void unknownKinds() {
        ImportParser.Parsed parsed = series(
                line(V2, "key", "tracking-stats", "ep_watch_count", "1"),
                episode("Final Space", "332353", 1, 1, "6218771", "2021-09-22 13:48:27"),
                line(V2, "key", "watch-movie-3f2a-0", "movie_name", "Heat", "uuid", "3f2a"),
                line(V2, "key", "watch-movie-77aa-0", "movie_name", "Alien", "uuid", "77aa"),
                line(V2, "key", "vote-episode-9", "series_name", "Final Space", "s_id", "332353"),
                line(V2, "series_name", "Final Space", "s_id", "332353"),
                line(V2, "key", "12345", "series_name", "Final Space"));

        assertThat(parsed.rows()).hasSize(1);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.notes()).contains("5 row(s) of a kind this import does not know are left out "
                + "(key vote-episode-…, key watch-movie-…, no key, other).");

        // A file of nothing but such rows names ten kinds and counts the rest.
        String[] rows = new String[12];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = line(V2, "key", "kind" + (char) ('a' + i) + "-thing-" + i, "series_name", "Final Space");
        }
        ImportParser.Parsed many = series(rows);
        assertThat(many.notes()).filteredOn(note -> note.contains("does not know")).singleElement()
                .satisfies(note -> assertThat(note).startsWith("12 row(s)").contains("key kinda-thing-…")
                        .contains("key kindj-thing-…").doesNotContain("kindk").endsWith(", other)."));
    }

    @Test
    @DisplayName("a series removed from the list in TV Time is left out; one kept for later is not")
    void removedSeries() {
        ImportParser.Parsed parsed = series(
                show("Removed", "1", "is_followed", "false"),
                show("Removed But For Later", "2", "is_followed", "false", "is_for_later", "1"),
                show("Not Said", "3", "is_followed", ""),
                show("Put Aside But For Later", "4", "is_archived", "true", "is_for_later", "true"),
                show("Put Aside", "5", "is_archived", "true"),
                // Removed after an episode: the episode stays.
                show("Removed After One", "6", "is_followed", "false"),
                episode("Removed After One", "6", 1, 1, "61", "2021-09-22 13:48:27"));

        assertThat(parsed.rows()).extracting(ImportRow::titleText, ImportRow::isWatchlistOnly).containsExactly(
                Tuple.tuple("Removed After One", false),
                Tuple.tuple("Removed But For Later", true),
                Tuple.tuple("Not Said", true),
                Tuple.tuple("Put Aside But For Later", true));
        assertThat(parsed.notes())
                .contains("1 series you had removed from your TV Time list are left out.")
                .anyMatch(note -> note.startsWith("1 series you had put aside"))
                .anyMatch(note -> note.startsWith("3 title(s) you had not watched yet"));
    }

    @Test
    @DisplayName("a special is season 0, or what the file calls one")
    void specials() {
        ImportParser.Parsed parsed = series(
                episode("Final Space", "332353", 0, 1, "1", "2021-09-22 13:48:27"),
                episode("Final Space", "332353", 2, 1, "2", "2021-09-22 13:48:27", "is_special", "true"),
                episode("Final Space", "332353", 3, 1, "3", "2021-09-22 13:48:27", "is_special", "1"),
                episode("Final Space", "332353", 1, 1, "4", "2021-09-22 13:48:27", "is_special", "0"));

        assertThat(parsed.rows()).extracting(ImportRow::sourceRef).containsExactly("tvtime:episode:4");
        assertThat(parsed.notes()).anyMatch(note -> note.startsWith("3 watched special(s)"));
    }

    @Test
    @DisplayName("<nil> in a cell is an empty cell")
    void nilCells() {
        ImportParser.Parsed parsed = series(
                show("Final Space", "332353", "is_for_later", "<nil>", "most_recent_ep_watched", "<nil>"),
                show("Date A Live", "264663", "most_recent_ep_watched", "map[ep_id:<nil> ep_no:<nil> s_no:<nil>]"),
                episode("<nil>", "264663", 1, 1, "<nil>", "<nil>", "updated_at", "2021-09-22 13:48:27"));

        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).extracting(ImportRow::titleText, ImportRow::isWatchlistOnly)
                .containsExactly(Tuple.tuple("Date A Live", false), Tuple.tuple("Final Space", true));
        assertThat(parsed.rows().getFirst().watchedAt()).isEqualTo(LocalDate.of(2021, 9, 22));
        assertThat(parsed.rows().getFirst().sourceRef()).doesNotContain("nil").doesNotContain("episode:");
        assertThat(parsed.notes()).noneMatch(note -> note.contains("does not know"));
    }

    @Test
    @DisplayName("an id of 0 is no id: two episodes stay two, and the series is matched by name")
    void zeroIds() {
        ImportParser.Parsed parsed = series(
                show("No Id", "0"),
                episode("Final Space", "0", 1, 1, "0", "2021-09-22 13:48:27"),
                episode("Final Space", "0", 1, 2, "0", "2021-09-22 13:48:27"));

        assertThat(parsed.rows()).hasSize(3).allSatisfy(row -> {
            assertThat(row.tvdbId()).isNull();
            assertThat(row.sourceRef()).doesNotContain("episode:0").doesNotContain("tvdb0");
        });
        assertThat(parsed.rows().stream().map(ImportRow::sourceRef).distinct()).hasSize(3);
        assertThat(parsed.notes())
                .anyMatch(note -> note.startsWith("3 episode(s) or series carry no TheTVDB id"))
                .noneMatch(note -> note.contains("appear twice"));
    }

    @Test
    @DisplayName("a time is read as text, with an offset, or as a count since 1970 in any unit")
    void times() {
        String csv = "series_name,s_id,s_no,ep_no,episode_id,created_at\n"
                + "A,1,1,1,11,2021-09-22T23:30:00Z\n"
                // Half past eleven at night in New York is the next day in UTC.
                + "A,1,1,2,12,2021-09-22 23:30:00.123456 -0500 EST\n"
                + "A,1,1,3,13,1632318507\n"
                + "A,1,1,4,14,1632318507000\n"
                + "A,1,1,5,15,1.632318507e+15\n"
                + "A,1,1,6,16,2021-09-22\n"
                + "A,1,1,7,17,22/09/2021\n"
                + "A,1,1,8,18,\n"
                + "A,1,1,9,19,0\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv, null);

        assertThat(parsed.rows()).extracting(ImportRow::watchedAt).containsExactly(
                LocalDate.of(2021, 9, 22), LocalDate.of(2021, 9, 23), LocalDate.of(2021, 9, 22),
                LocalDate.of(2021, 9, 22), LocalDate.of(2021, 9, 22), LocalDate.of(2021, 9, 22),
                null, null, null);
        // Said, with what the file wrote, so the format can be added.
        assertThat(parsed.notes()).filteredOn(note -> note.contains("does not know")).singleElement()
                .satisfies(note -> assertThat(note).startsWith("1 viewing(s)").contains("22/09/2021"));
    }

    @Test
    @DisplayName("times that cannot be read are counted by the viewing, and a day no viewing can have is not one")
    void unreadableTimes() {
        ImportParser.Parsed parsed = series(
                // Both of its times.
                episode("A", "1", 1, 1, "11", "yesterday", "updated_at", "the day before"),
                // One of them, and listed twice.
                episode("A", "1", 1, 2, "12", "soon", "updated_at", "2021-09-22 13:48:27"),
                episode("A", "1", 1, 2, "12", "soon", "updated_at", "2021-09-22 13:48:27"),
                episode("A", "1", 1, 3, "13", "1985-07-03 10:00:00"),
                episode("A", "1", 1, 4, "14", "1990-01-01 00:00:00"),
                episode("A", "1", 1, -1, "15", "2021-09-22 13:48:27"),
                // Unreadable where it was watched, readable where it was watched again.
                episode("A", "1", 1, 5, "16", "once"),
                episode("A", "1", 1, 5, "16", "2022-03-03 20:00:00", "key", "rewatch-episode-5e-0"));

        assertThat(parsed.rows()).extracting(ImportRow::episodeNumber, ImportRow::watchedAt).containsExactly(
                Tuple.tuple(1, null), Tuple.tuple(2, LocalDate.of(2021, 9, 22)), Tuple.tuple(3, null),
                Tuple.tuple(4, LocalDate.of(1990, 1, 1)), Tuple.tuple(5, LocalDate.of(2022, 3, 3)));
        assertThat(parsed.notes()).filteredOn(note -> note.contains("does not know")).singleElement()
                .satisfies(note -> assertThat(note).startsWith("2 viewing(s)").contains("\"yesterday\""));
        // A number below nothing is not an episode's number.
        assertThat(parsed.problems())
                .containsExactly("Line 7: a watched episode without its season and episode number.");
    }

    @Test
    @DisplayName("rows that cannot be read are listed up to a point, then counted")
    void unreadableRows() {
        String[] rows = new String[32];
        for (int i = 0; i < 30; i++) {
            rows[i] = line(V2, "key", "watch-episode-" + i + "-0", "series_name", "Final Space", "s_id", "332353",
                    "ep_id", String.valueOf(i + 1));
        }
        rows[30] = line(V2, "key", "watch-episode-99-0", "season_number", "1", "episode_number", "1", "ep_id", "99");
        rows[31] = episode("Final Space", "332353", 1, 1, "6218771", "2021-09-22 13:48:27");

        ImportParser.Parsed parsed = series(rows);

        assertThat(parsed.rows()).hasSize(1);
        assertThat(parsed.problems()).hasSize(21);
        assertThat(parsed.problems().getFirst())
                .isEqualTo("Line 2: a watched episode without its season and episode number.");
        assertThat(parsed.problems().getLast()).isEqualTo("And 11 more row(s) like these.");
    }

    @Test
    @DisplayName("a series said to be begun with no episode listed is reported, not put on the Watchlist")
    void begunWithoutEpisodes() {
        ImportParser.Parsed parsed = series(
                show("Half There", "7", "most_recent_ep_watched", "map[ep_id:70 ep_no:3 s_no:1]"));

        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement()
                .satisfies(problem -> assertThat(problem).startsWith("\"Half There\""));
    }

    @Test
    @DisplayName("an episode the file lists twice is imported once")
    void duplicates() {
        String row = episode("Final Space", "332353", 1, 1, "6218771", "2021-09-22 13:48:27");

        ImportParser.Parsed parsed = series(row, row);

        assertThat(parsed.rows()).hasSize(1);
        assertThat(parsed.notes()).anyMatch(note -> note.startsWith("1 entr(ies) appear twice"));
    }

    @Test
    @DisplayName("a film without a uuid is still one film, and its rows are still joined")
    void filmWithoutUuid() {
        String csv = "key,type,entity_type,uuid,movie_name,release_date,rewatch_count,watch_date\n"
                + "follow-x,follow,movie,,Heat,1995-12-15,,\n"
                + "watch-x,watch,movie,,Heat,1995-12-15,0,1.632318507e+15\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv, null);

        assertThat(parsed.rows()).singleElement().satisfies(row -> {
            assertThat(row.isWatchlistOnly()).isFalse();
            assertThat(row.year()).isEqualTo(1995);
            assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2021, 9, 22));
            assertThat(row.sourceRef()).startsWith("tvtime:");
        });
        assertThat(parsed.notes()).noneMatch(note -> note.contains("rewatched"));
    }

    @Test
    @DisplayName("a film watched again is watched, once, on the earliest day")
    void filmRewatched() {
        ImportParser.Parsed parsed = ImportParser.parse(FILMS
                // Only followed and watched again.
                + film("follow", "aa11", "Heat", "1995-12-15 00:00:00", "2019-01-01 09:00:00")
                + film("rewatch", "aa11", "Heat", "1995-12-15 00:00:00", "2022-05-05 21:00:00")
                + film("rewatch", "bb22", "Alien", "1979-05-25 00:00:00", "2018-03-03 21:00:00")
                + film("watch", "bb22", "Alien", "1979-05-25 00:00:00", "2020-06-06 21:00:00")
                + film("like", "cc33", "Fargo", "1996-03-08 00:00:00", "2020-06-06 21:00:00")
                + film("watch", "dd44", "Ronin", "0000-00-00 00:00:00", "long ago"), "tracking-prod-records.csv");

        assertThat(parsed.rows())
                .extracting(ImportRow::titleText, ImportRow::isWatchlistOnly, ImportRow::watchedAt, ImportRow::year)
                .containsExactly(Tuple.tuple("Heat", false, LocalDate.of(2022, 5, 5), 1995),
                        Tuple.tuple("Alien", false, LocalDate.of(2018, 3, 3), 1979),
                        Tuple.tuple("Ronin", false, null, null));
        assertThat(parsed.notes())
                .anyMatch(note -> note.startsWith("2 title(s) or episode(s) were rewatched"))
                .contains("1 row(s) of a kind this import does not know are left out (type like).")
                .anyMatch(note -> note.startsWith("1 viewing(s) carry a date") && note.contains("\"long ago\""));
    }

    @Test
    @DisplayName("a films table without the type column is read by its keys")
    void filmTypeFromKey() {
        // With the series' columns and a key, as the series' table has them:
        // its rows say it is the films'.
        String header = "key,entity_type,uuid,movie_name,release_date,series_name,s_id,created_at\n";
        String csv = header
                + line(header, "key", "follow-aa11-0", "uuid", "aa11", "movie_name", "Heat", "release_date", "1995-12-15")
                + line(header, "key", "watch-aa11-0", "uuid", "aa11", "movie_name", "Heat", "created_at", "2022-05-05 21:00:00")
                + line(header, "key", "towatch-bb22", "uuid", "bb22", "movie_name", "Alien")
                + line(header, "key", "follow-cc33-0", "uuid", "cc33", "movie_name", "Fargo")
                + line(header, "key", "rewatch-cc33-0", "uuid", "cc33", "movie_name", "Fargo", "created_at", "2020-01-01 21:00:00")
                + line(header, "key", "like-dd44-0", "uuid", "dd44", "movie_name", "Ronin")
                + line(header, "uuid", "ee55", "movie_name", "Thief");

        ImportParser.Parsed parsed = ImportParser.parse(csv, "films.csv");

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.rows()).extracting(ImportRow::titleText, ImportRow::isWatchlistOnly, ImportRow::watchedAt)
                .containsExactly(Tuple.tuple("Heat", false, LocalDate.of(2022, 5, 5)),
                        Tuple.tuple("Alien", true, null),
                        Tuple.tuple("Fargo", false, LocalDate.of(2020, 1, 1)));
        assertThat(parsed.rows()).allSatisfy(row -> assertThat(row.titleType()).isEqualTo(TitleType.MOVIE));
        assertThat(parsed.notes())
                .anyMatch(note -> note.startsWith("1 title(s) or episode(s) were rewatched"))
                .contains("2 row(s) of a kind this import does not know are left out (key like-…, no type).");
    }

    @Test
    @DisplayName("TV Time's files in a shape they never had are said to be, with what they have, and the rest is read")
    void wrongShape() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "tracking-prod-records-v2.csv", "a,b\n1,2\n",
                "tracking-prod-records.csv", FILMS_FILE,
                "seen_episode_latest.csv", "")));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.rows()).hasSize(3);
        assertThat(parsed.problems()).containsExactly(
                "tracking-prod-records-v2.csv is not in the shape TV Time's export had and was left out. "
                        + "Its columns: a, b.",
                "seen_episode_latest.csv is not in the shape TV Time's export had and was left out. It is empty.");

        // A header as long as a table's is cut.
        String wide = String.join(",", java.util.Collections.nCopies(80, "some_column")) + "\n1\n";
        assertThat(ImportParser.parseZip(zip(files("tracking-prod-records.csv", wide))).problems()).singleElement()
                .satisfies(problem -> assertThat(problem).endsWith("….").hasSizeLessThan(420));
    }

    @Test
    @DisplayName("files that hold nothing say so")
    void nothingInIt() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files("tracking-prod-records-v2.csv", V2)));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement()
                .satisfies(problem -> assertThat(problem).startsWith("TV Time's files hold no"));
    }

    @Test
    @DisplayName("a ZIP that is neither export says which two it could have been")
    void foreignZip() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files("notes.csv", "a,b\n1,2\n")));

        assertThat(parsed.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(parsed.problems()).singleElement()
                .satisfies(problem -> assertThat(problem).contains("Letterboxd").contains("TV Time"));
    }

    @Test
    @DisplayName("a ZIP with a password, or one cut short, says what to do next")
    void unreadableZip() throws Exception {
        byte[] locked = zip(files("tracking-prod-records-v2.csv", SERIES_FILE));
        // The bit of an entry's header that says it is encrypted.
        locked[6] |= 1;

        ImportParser.Parsed parsed = ImportParser.parseZip(locked);

        assertThat(parsed.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement().satisfies(problem -> assertThat(problem)
                .startsWith("That ZIP is protected by a password")
                .contains("tracking-prod-records-v2.csv").contains("tracking-prod-records.csv")
                .doesNotContain("encrypted"));

        StringBuilder long1 = new StringBuilder(V2);
        for (int i = 0; i < 3000; i++) {
            long1.append(episode("Series " + i * 7919, String.valueOf(i * 31), 1, i, String.valueOf(i * 104729),
                    "2021-09-22 13:48:27"));
        }
        byte[] whole = zip(files("tracking-prod-records-v2.csv", long1.toString()));
        ImportParser.Parsed cut = ImportParser.parseZip(Arrays.copyOf(whole, whole.length / 2));

        assertThat(cut.source()).isEqualTo(ImportSource.UNKNOWN);
        assertThat(cut.problems()).singleElement().satisfies(problem -> assertThat(problem)
                .startsWith("That ZIP file could not be read. It may be damaged or cut short")
                .doesNotContain("ZLIB"));
    }

    @Test
    @DisplayName("a ZIP with a Letterboxd export beside TV Time's reads TV Time's and says so")
    void bothExports() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "tracking-prod-records-v2.csv", SERIES_FILE,
                "watched.csv", "Date,Name,Year,Letterboxd URI\n2023-06-06,Fargo,1996,https://boxd.it/f2\n")));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.rows()).hasSize(3);
        assertThat(named(parsed, "Fargo")).isEmpty();
        assertThat(parsed.problems()).containsExactly(
                "This ZIP holds a Letterboxd export too, which was not read. Import that one on its own.");

        // A file of that name which is not Letterboxd's is nothing to speak of.
        ImportParser.Parsed alone = ImportParser.parseZip(zip(files(
                "tracking-prod-records-v2.csv", SERIES_FILE,
                "ratings.csv", "episode_id,rating\n1,5\n")));
        assertThat(alone.problems()).isEmpty();
        assertThat(alone.rows()).hasSize(3);
    }

    @Test
    @DisplayName("a cell far longer than any id, number or time is not read as one")
    void veryLongCells() {
        String digits = "1".repeat(1_000_000);
        String csv = "series_name,s_id,s_no,ep_no,episode_id,created_at\n"
                + "A," + digits + ",1,1," + digits + "," + digits + "\n";

        ImportParser.Parsed parsed = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> ImportParser.parse(csv, null));

        assertThat(parsed.rows()).singleElement().satisfies(row -> {
            assertThat(row.tvdbId()).isNull();
            assertThat(row.watchedAt()).isNull();
            assertThat(row.sourceRef()).startsWith("tvtime:").hasSizeLessThan(200);
        });
        assertThat(parsed.notes()).filteredOn(note -> note.contains("does not know")).singleElement()
                .satisfies(note -> assertThat(note).hasSizeLessThan(200));

        ImportParser.Parsed rated = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> ImportParser.parse("title,rating\nHeat," + digits + "\n", null));
        assertThat(rated.rows()).singleElement().satisfies(row -> assertThat(row.rating()).isNull());
    }
}
