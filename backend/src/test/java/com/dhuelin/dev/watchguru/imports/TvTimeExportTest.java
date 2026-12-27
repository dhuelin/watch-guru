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
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TV Time's own export: a ZIP of CSV files (#421).
 *
 * <p>The files here are made up, in the shape that people who took their own
 * export apart describe (docs/IMPORT.md names them). No real export was at
 * hand when this was written.
 */
class TvTimeExportTest {

    private static final String SERIES_HEADER = "key,series_name,s_id,is_followed,is_for_later,is_archived,"
            + "most_recent_ep_watched,season_number,episode_number,ep_id,is_special,created_at,updated_at,"
            + "series_follow_count,ep_watch_count\n";

    /** Two series, one of them only on the list, and one put aside. */
    private static final String SERIES = SERIES_HEADER
            + "tracking-stats,,,,,,,,,,,,,3,3\n"
            + "user-series-332353,Final Space,332353,true,false,false,"
            + "map[ep_id:6.537947e+06 ep_no:2 s_no:1 uuid:0b7f watch_date:1.632318507e+15],,,,,"
            + "2021-09-20 10:00:00,2021-09-22 13:48:27,,\n"
            + "watch-episode-6218771,Final Space,332353,,,,,1,1,6218771,false,"
            + "2021-09-22 13:48:27,2021-09-22 13:48:27,,\n"
            // The id as the export writes a large number, and touched again later.
            + "watch-episode-6537947,Final Space,332353,,,,,1,2,6.537947e+06,false,"
            + "2021-09-22 13:48:27,2021-10-02 08:00:00,,\n"
            + "watch-episode-6492985,Final Space,332353,,,,,0,1,6492985,true,"
            + "2021-09-23 10:00:00,2021-09-23 10:00:00,,\n"
            + "user-series-264663,Date A Live,264663,true,true,false,,,,,,"
            + "2021-01-01 00:00:00,2021-01-01 00:00:00,,\n"
            + "user-series-555,\"Given Up, Quickly\",555,false,false,true,map[],,,,,"
            + "2020-01-01 00:00:00,2020-01-01 00:00:00,,\n";

    private static final String FILMS_HEADER =
            "key,type,entity_type,uuid,movie_name,release_date,runtime,rewatch_count,created_at,updated_at\n";

    /** A film watched twice, one to watch, one only followed, and a record of another kind. */
    private static final String FILMS = FILMS_HEADER
            + "count-watch-movie,,,,,,,,,\n"
            + "follow-ffc9cb1e-0,follow,movie,ffc9cb1e,Jurassic Park III,2001-07-18 00:00:00,,,"
            + "2021-09-25 12:27:15,2021-09-25 12:27:15\n"
            + "watch-ffc9cb1e-0,watch,movie,ffc9cb1e,Jurassic Park III,2001-07-18 00:00:00,5520,1,"
            + "2021-09-25 12:27:15,2023-02-01 20:00:00\n"
            + "follow-fc6f2a04-0,follow,movie,fc6f2a04,The Wild Robot,2024-09-12 00:00:00,,,"
            + "2024-10-01 09:00:00,2024-10-01 09:00:00\n"
            + "towatch-fc6f2a04,towatch,movie,fc6f2a04,The Wild Robot,2024-09-12 00:00:00,,,"
            + "2024-10-01 09:00:00,2024-10-01 09:00:00\n"
            + "follow-aa11bb22-0,follow,movie,aa11bb22,\"Heat\",1995-12-15 00:00:00,,,"
            + "2022-05-05 09:00:00,2022-05-05 09:00:00\n"
            + "follow-cc33dd44-0,follow,series,cc33dd44,Not A Film,2010-01-01 00:00:00,,,"
            + "2022-05-05 09:00:00,2022-05-05 09:00:00\n";

    private static final String SEEN = "episode_season_number,episode_number,user_id,episode_id,created_at,"
            + "updated_at,tv_show_name\n"
            + "1,1,42,6218771,2021-09-22 13:48:27,2021-09-22 13:48:27,Final Space\n"
            + "1,2,42,6537947,2021-09-22 13:48:27,2021-09-22 13:48:27,Final Space\n"
            + "0,1,42,6492985,2021-09-23 10:00:00,2021-09-23 10:00:00,Final Space\n";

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

    @Test
    @DisplayName("the ZIP as it was downloaded: episodes, films and what was only on the list")
    void exportZip() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "profile.csv", "email,name\nsomebody@example.com,Somebody\n",
                "tracking-prod-records-v2.csv", SERIES,
                "tracking-prod-records.csv", FILMS,
                "seen_episode_latest.csv", SEEN)));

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
            // The earlier of the two times a row carries: the later one
            // moves when the episode is touched again.
            assertThat(row.watchedAt()).isEqualTo(LocalDate.of(2021, 9, 22));
        });
        // The reference TV Time Out's file gives the same episode, so one
        // imported from both is one viewing.
        assertThat(finalSpace).extracting(ImportRow::sourceRef)
                .containsExactly("tvtime:episode:6218771", "tvtime:episode:6537947");

        assertThat(named(parsed, "Date A Live")).singleElement().satisfies(row -> {
            assertThat(row.isWatchlistOnly()).isTrue();
            assertThat(row.tvdbId()).isEqualTo(264663L);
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
                .anyMatch(note -> note.startsWith("1 watched special(s)"))
                .anyMatch(note -> note.startsWith("1 title(s) or episode(s) were rewatched"))
                .anyMatch(note -> note.startsWith("1 series you had put aside"))
                .anyMatch(note -> note.contains("matched by name and year"))
                .noneMatch(note -> note.contains("no TheTVDB id"))
                .noneMatch(note -> note.contains("does not know"))
                // The list of seen episodes holds the same ones again, and
                // is left alone where the series file was read.
                .noneMatch(note -> note.contains("appear twice"));
        assertThat(parsed.notes().getLast()).startsWith("Favourites");
    }

    @Test
    @DisplayName("an export unpacked and zipped again, inside a folder, still reads")
    void inAFolder() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "gdpr-data/Tracking-Prod-Records-V2.csv", SERIES,
                "gdpr-data/old/tracking-prod-records-v2.csv", SERIES_HEADER)));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(named(parsed, "Final Space")).hasSize(2);
    }

    @Test
    @DisplayName("one CSV out of the ZIP, picked on its own, is read as what it is")
    void oneFileOnItsOwn() {
        ImportParser.Parsed series = ImportParser.parse(SERIES, "tracking-prod-records-v2.csv");
        assertThat(series.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(series.rows()).hasSize(3);

        // By its columns, not its name.
        ImportParser.Parsed films = ImportParser.parse(FILMS, "films.csv");
        assertThat(films.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(films.rows()).hasSize(3);
    }

    @Test
    @DisplayName("the other names a column goes by, and a file without the key column")
    void otherColumnNames() {
        String csv = "series_name,s_id,s_no,ep_no,episode_id,updated_at\n"
                + "Final Space,332353,1,1,6218771,2021-09-22 13:48:27\n"
                + "Final Space,332353,1.0,2e+00,6537947,2021-09-22 13:48:27\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv, null);

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.problems()).isEmpty();
        assertThat(parsed.rows()).extracting(ImportRow::seasonNumber, ImportRow::episodeNumber, ImportRow::sourceRef)
                .containsExactly(Tuple.tuple(1, 1, "tvtime:episode:6218771"),
                        Tuple.tuple(1, 2, "tvtime:episode:6537947"));
    }

    @Test
    @DisplayName("without the series file, the list of seen episodes is read, by name")
    void seenEpisodes() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files("seen_episode_latest.csv", SEEN)));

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
    }

    @Test
    @DisplayName("an episode row takes its series' id from the series' own row")
    void idFromTheSeriesRow() {
        String csv = SERIES_HEADER
                + "user-series-332353,Final Space,332353,true,false,false,,,,,,,,,\n"
                + "watch-episode-1,final space,,,,,,1,1,,false,2021-09-22 13:48:27,,,\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv, null);

        assertThat(parsed.rows()).singleElement().satisfies(row -> {
            assertThat(row.tvdbId()).isEqualTo(332353L);
            assertThat(row.isEpisode()).isTrue();
            // No id of its own: the reference is made of what it is.
            assertThat(row.sourceRef()).startsWith("tvtime:").doesNotContain("null");
        });
        assertThat(parsed.notes()).noneMatch(note -> note.contains("no TheTVDB id"));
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
        assertThat(parsed.notes()).filteredOn(note -> note.contains("does not know"))
                .singleElement().satisfies(note -> assertThat(note).startsWith("1 date(s)").contains("22/09/2021"));
    }

    @Test
    @DisplayName("rows that cannot be read are listed up to a point, then counted")
    void unreadableRows() {
        StringBuilder csv = new StringBuilder(SERIES_HEADER);
        for (int i = 0; i < 30; i++) {
            csv.append("watch-episode-").append(i).append(",Final Space,332353,,,,,,,").append(i).append(",,,,,\n");
        }
        csv.append("watch-episode-99,,332353,,,,,1,1,99,,,,,\n");
        csv.append("watch-episode-6218771,Final Space,332353,,,,,1,1,6218771,,2021-09-22 13:48:27,,,\n");

        ImportParser.Parsed parsed = ImportParser.parse(csv.toString(), null);

        assertThat(parsed.rows()).hasSize(1);
        assertThat(parsed.problems()).hasSize(21);
        assertThat(parsed.problems().getFirst()).isEqualTo("Line 2: a watched episode without its season and episode number.");
        assertThat(parsed.problems().getLast()).isEqualTo("And 11 more row(s) like these.");
    }

    @Test
    @DisplayName("a series said to be begun with no episode listed is reported, not put on the Watchlist")
    void begunWithoutEpisodes() {
        String csv = SERIES_HEADER
                + "user-series-7,Half There,7,true,false,false,map[ep_id:70 ep_no:3 s_no:1],,,,,,,,\n";

        ImportParser.Parsed parsed = ImportParser.parse(csv, null);

        assertThat(parsed.rows()).isEmpty();
        assertThat(parsed.problems()).singleElement()
                .satisfies(problem -> assertThat(problem).startsWith("\"Half There\""));
    }

    @Test
    @DisplayName("an episode the file lists twice is imported once")
    void duplicates() {
        String row = "watch-episode-6218771,Final Space,332353,,,,,1,1,6218771,,2021-09-22 13:48:27,,,\n";

        ImportParser.Parsed parsed = ImportParser.parse(SERIES_HEADER + row + row, null);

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
    @DisplayName("TV Time's files in a shape they never had are said to be, and the rest is read")
    void wrongShape() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files(
                "tracking-prod-records-v2.csv", "a,b\n1,2\n",
                "tracking-prod-records.csv", FILMS)));

        assertThat(parsed.source()).isEqualTo(ImportSource.TV_TIME);
        assertThat(parsed.rows()).hasSize(3);
        assertThat(parsed.problems()).singleElement()
                .satisfies(problem -> assertThat(problem).startsWith("tracking-prod-records-v2.csv is not"));
    }

    @Test
    @DisplayName("files that hold nothing say so")
    void nothingInIt() throws Exception {
        ImportParser.Parsed parsed = ImportParser.parseZip(zip(files("tracking-prod-records-v2.csv", SERIES_HEADER)));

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
}
